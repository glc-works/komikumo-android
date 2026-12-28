package mihon.sync.engine

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mihon.data.extension.repository.ExtensionStoreRepositoryImpl
import mihon.sync.config.SyncPreferences
import mihon.sync.crypto.SyncE2eCipher
import mihon.sync.db.SyncStateDatabase
import mihon.sync.model.DeviceHead
import mihon.sync.model.OpFileEntry
import mihon.sync.model.SyncBackendType
import mihon.sync.model.SyncInstalledExtension
import mihon.sync.model.SyncMangaRef
import mihon.sync.model.SyncOpType
import mihon.sync.model.SyncOperation
import mihon.sync.remote.SyncRemoteException
import mihon.sync.remote.SyncRemoteStorage
import mihon.sync.remote.SyncStorageFactory
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.data.category.CategoryRepositoryImpl
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.history.HistoryRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.NewCategory
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Instant

class SyncEngineEndToEndTest {

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    private class InMemoryRemoteStorage : SyncRemoteStorage {
        val files = ConcurrentHashMap<String, ByteArray>()
        val writtenPaths = mutableListOf<String>()
        val deletedPaths = mutableListOf<String>()

        override suspend fun testConnection(): Result<Unit> = Result.success(Unit)

        override suspend fun ensureDirectory(relativePath: String) = Unit

        override suspend fun listDirectories(relativePath: String): List<String> {
            val prefix = relativePath.trim('/').let { if (it.isEmpty()) "" else "$it/" }
            return files.keys
                .filter { it.startsWith(prefix) }
                .mapNotNull { key ->
                    val rest = key.removePrefix(prefix)
                    val slash = rest.indexOf('/')
                    if (slash > 0) rest.substring(0, slash) else null
                }
                .distinct()
                .sorted()
        }

        override suspend fun getBytes(relativePath: String): ByteArray? = files[relativePath.trim('/')]

        override suspend fun putBytes(relativePath: String, bytes: ByteArray, contentType: String) {
            val clean = relativePath.trim('/')
            files[clean] = bytes
            writtenPaths += clean
        }

        override suspend fun delete(relativePath: String) {
            val clean = relativePath.trim('/')
            files.remove(clean)
            deletedPaths += clean
        }
    }

    private data class DeviceNode(
        val deviceId: String,
        val syncDb: SyncStateDatabase,
        val preferences: SyncPreferences,
        val recorder: SyncEventRecorder,
        val engine: SyncEngine,
        val mangaRepo: MangaRepositoryImpl,
        val chapterRepo: ChapterRepositoryImpl,
        val historyRepo: HistoryRepositoryImpl,
        val categoryRepo: CategoryRepositoryImpl,
        val scopeHolder: SyncProfileScopeHolder,
        val installedExtensions: FakeInstalledExtensionsProvider,
    )

    private class FakeInstalledExtensionsProvider : InstalledExtensionsProvider {
        var read: () -> List<SyncInstalledExtension>? = { null }

        override suspend fun installedExtensions(): List<SyncInstalledExtension>? = read()
    }

    private fun TestScope.createDevice(deviceId: String): DeviceNode {
        val prefStore = InMemoryPreferenceStore(
            sequenceOf(
                InMemoryPreferenceStore.InMemoryPreference("sync_device_id", deviceId, ""),
            ),
        )
        val prefs = SyncPreferences(prefStore).apply {
            backendType.set(SyncBackendType.GLC_DRIVE)
            deviceName.set("Device $deviceId")
        }
        val syncDb = SyncStateDatabase(BundledSQLiteDriver(), ":memory:", json)
        val mangaRepo = mockk<MangaRepositoryImpl>(relaxed = true)
        val chapterRepo = mockk<ChapterRepositoryImpl>(relaxed = true)
        val historyRepo = mockk<HistoryRepositoryImpl>(relaxed = true)
        val categoryRepo = mockk<CategoryRepositoryImpl>(relaxed = true)
        val extRepo = mockk<ExtensionStoreRepositoryImpl>(relaxed = true)
        val trackRepo = mockk<tachiyomi.data.track.TrackRepositoryImpl>(relaxed = true)
        val storageFactory = mockk<SyncStorageFactory>(relaxed = true)
        val scopeHolder = SyncProfileScopeHolder()
        val installedExtensions = FakeInstalledExtensionsProvider()

        val recorder = SyncEventRecorder(syncDb, prefs, backgroundScope, trackRepo)
        val applier = SyncApplier(syncDb, mangaRepo, chapterRepo, historyRepo, categoryRepo, extRepo, trackRepo)
        val engine = SyncEngine(
            syncDb = syncDb,
            preferences = prefs,
            storageFactory = storageFactory,
            eventRecorder = recorder,
            applier = applier,
            json = json,
            mangaRepository = mangaRepo,
            chapterRepository = chapterRepo,
            historyRepository = historyRepo,
            categoryRepository = categoryRepo,
            extensionStoreRepository = extRepo,
            trackRepository = trackRepo,
            installedExtensionsProvider = installedExtensions,
            profileScopeHolder = scopeHolder,
        )
        return DeviceNode(
            deviceId = deviceId,
            syncDb = syncDb,
            preferences = prefs,
            recorder = recorder,
            engine = engine,
            mangaRepo = mangaRepo,
            chapterRepo = chapterRepo,
            historyRepo = historyRepo,
            categoryRepo = categoryRepo,
            scopeHolder = scopeHolder,
            installedExtensions = installedExtensions,
        )
    }

    private fun syncedExtension(id: Int) = SyncInstalledExtension(
        pkgName = "ext.pkg$id",
        name = "Extension $id",
        signatures = listOf("key"),
    )

    private suspend fun InMemoryRemoteStorage.head(deviceId: String, root: String = "devices"): DeviceHead {
        val bytes = getBytes("$root/$deviceId/head.json")!!
        return json.decodeFromString(DeviceHead.serializer(), bytes.toString(Charsets.UTF_8))
    }

    @Test
    fun `two devices sync via isolated per-device logs with idempotent replay`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devA = createDevice("dev-a")
        val devB = createDevice("dev-b")

        val mangaA = Manga.create().copy(id = 1L, source = 42L, url = "/m/sakamoto", title = "Sakamoto Days")
        val chA = Chapter.create().copy(
            id = 10L,
            mangaId = 1L,
            url = "/c/7",
            name = "Chapter 7",
            number = "7",
            read = true,
            lastPageRead = 21,
        )

        val mangaB = mangaA.copy(id = 101L)
        val chB = chA.copy(id = 201L, mangaId = 101L, read = false, lastPageRead = 0)
        coEvery { devB.mangaRepo.getMangaByUrlAndSourceId("/m/sakamoto", 42L) } returns mangaB
        coEvery { devB.chapterRepo.getChapterByUrlAndMangaId("/c/7", 101L) } returns chB

        // Device A records chapter read + history and syncs
        devA.recorder.recordChapterProgress(mangaA, chA, debounce = false)
        devA.recorder.recordHistoryUpsert(mangaA, chA, readAtMs = 1_700_000_000_000L, readDurationMs = 45_000L)
        val pushResult = devA.engine.syncNow(remote)
        pushResult.pushedOps shouldBe 2
        pushResult.pulledOps shouldBe 0
        remote.writtenPaths.all { it.startsWith("devices/dev-a/") } shouldBe true

        // Device B pulls Device A's delta without ever writing to devices/dev-a/
        val pullResult = devB.engine.syncNow(remote)
        pullResult.pulledOps shouldBe 2
        remote.writtenPaths.none { it.startsWith("devices/dev-b/") && it.contains("ops/") } shouldBe true
        coVerify(exactly = 1) {
            devB.chapterRepo.update(
                match {
                    it.id == 201L && it.read == true &&
                        it.lastPageRead == 21
                },
            )
        }
        coVerify(exactly = 1) {
            devB.historyRepo.upsertHistory(
                match { it.chapterId == 201L && it.readAt == Instant.fromEpochMilliseconds(1_700_000_000_000L) },
            )
        }

        // Second sync on Device B is a no-op (cursor already at Device A's headSeq)
        val secondPull = devB.engine.syncNow(remote)
        secondPull.pulledOps shouldBe 0
        secondPull.pushedOps shouldBe 0
        devB.syncDb.getPeerNames()["dev-a"] shouldBe "Device dev-a"
        devB.syncDb.getAllPeerCursors().map { it.deviceId } shouldContainExactly listOf("dev-a")

        devA.syncDb.close()
        devB.syncDb.close()
    }

    @Test
    fun `compaction creates snapshot, deletes old op files, and hydrates fresh Device C`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devA = createDevice("dev-a")
        val devC = createDevice("dev-c")

        val mangaA = Manga.create().copy(id = 1L, source = 7L, url = "/m/onepiece", title = "One Piece")
        val chA = Chapter.create().copy(
            id = 2L,
            mangaId = 1L,
            url = "/c/1100",
            name = "Chapter 1100",
            number = "1100",
            read = true,
        )

        val mangaC = mangaA.copy(id = 55L)
        val chC = chA.copy(id = 66L, mangaId = 55L, read = false, lastPageRead = 0)
        coEvery { devC.mangaRepo.getMangaByUrlAndSourceId("/m/onepiece", 7L) } returns mangaC
        coEvery { devC.chapterRepo.getChapterByUrlAndMangaId("/c/1100", 55L) } returns chC

        // Push COMPACTION_FILE_THRESHOLD individual delta batches from Device A to trigger compaction
        var compacted = false
        for (i in 1..SyncEngine.COMPACTION_FILE_THRESHOLD) {
            devA.recorder.recordChapterProgress(
                manga = mangaA,
                chapter = chA.copy(lastPageRead = i),
                debounce = false,
            )
            val res = devA.engine.syncNow(remote)
            if (res.compacted) compacted = true
        }
        compacted shouldBe true

        val headBytes = remote.getBytes("devices/dev-a/head.json")
        headBytes shouldNotBe null
        val head = json.decodeFromString(DeviceHead.serializer(), headBytes!!.toString(Charsets.UTF_8))
        head.snapshotFile shouldNotBe null
        head.opFiles shouldContainExactly emptyList()
        remote.deletedPaths.size shouldBe SyncEngine.COMPACTION_FILE_THRESHOLD - 1

        // Fresh Device C joins after compaction and hydrates directly from snapshot-*.jsonl.gz
        val hydrateResult = devC.engine.syncNow(remote)
        hydrateResult.pulledOps shouldBe 1
        coVerify(exactly = 1) {
            devC.chapterRepo.update(match { it.id == 66L && it.lastPageRead == SyncEngine.COMPACTION_FILE_THRESHOLD })
        }

        devA.syncDb.close()
        devC.syncDb.close()
    }

    @Test
    fun `initial bootstrap chunks queries over 500 favorites and uploads a single compacted snapshot`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devA = createDevice("dev-a")

        val totalManga = 1_050
        val favorites = (1..totalManga).map { idx ->
            Manga.create().copy(
                id = idx.toLong(),
                source = 99L,
                url = "/m/$idx",
                title = "Series $idx",
                favoriteAt = Instant.fromEpochMilliseconds(1_700_000_000_000L + idx),
            )
        }
        val observedChunkSizes = mutableListOf<Int>()
        coEvery { devA.mangaRepo.getFavorites() } returns favorites
        coEvery { devA.chapterRepo.getChaptersByMangaIds(any()) } answers {
            val ids = firstArg<List<Long>>()
            observedChunkSizes += ids.size
            emptyMap()
        }
        coEvery { devA.historyRepo.getHistoryByMangaIds(any()) } answers {
            val ids = firstArg<List<Long>>()
            observedChunkSizes += ids.size
            emptyMap()
        }

        val result = devA.engine.syncNow(remote)

        result.pushedOps shouldBe totalManga
        result.compacted shouldBe true
        // Single compacted snapshot + head.json only (no O(N^2) repeated batch/compaction uploads)
        remote.writtenPaths.size shouldBe 2
        observedChunkSizes.isNotEmpty() shouldBe true
        observedChunkSizes.all { it <= SyncEngine.SQLITE_IN_CHUNK_SIZE } shouldBe true
        devA.syncDb.getPendingOutboxCount() shouldBe 0

        devA.syncDb.close()
    }

    @Test
    fun `corrupt peer files are reported and kept for retry`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devB = createDevice("dev-b")

        val peerHead = DeviceHead(
            schemaVersion = DeviceHead.SCHEMA_VERSION,
            deviceId = "dev-corrupt",
            deviceName = "Broken Peer",
            headSeq = 5L,
            snapshotSeq = 2L,
            snapshotFile = "snapshot-00000002.jsonl.gz",
            opFiles = listOf(
                OpFileEntry(
                    file = "ops/00000003-00000005.jsonl.gz",
                    startSeq = 3L,
                    endSeq = 5L,
                    count = 3,
                ),
            ),
            updatedAt = 1_700_000_000_000L,
        )
        remote.putBytes(
            "devices/dev-corrupt/head.json",
            json.encodeToString(DeviceHead.serializer(), peerHead).toByteArray(Charsets.UTF_8),
            "application/json",
        )
        remote.putBytes(
            "devices/dev-corrupt/snapshot-00000002.jsonl.gz",
            byteArrayOf(0x01, 0x02, 0x03, 0x04),
            "application/gzip",
        )
        remote.putBytes(
            "devices/dev-corrupt/ops/00000003-00000005.jsonl.gz",
            byteArrayOf(0x05, 0x06, 0x07, 0x08),
            "application/gzip",
        )

        val outcome = runCatching { devB.engine.syncNow(remote) }
        (outcome.exceptionOrNull() is SyncIncompleteException) shouldBe true
        outcome.exceptionOrNull()?.message shouldBe
            "Couldn't read 2 sync files from Broken Peer. Some changes are missing. Will retry on the next sync."
        devB.preferences.lastSyncAtMs.get() shouldBe 0L
        devB.syncDb.getFailedPeerFiles("dev-corrupt").map { it.file } shouldContainExactly
            listOf("snapshot-00000002.jsonl.gz", "ops/00000003-00000005.jsonl.gz")

        devB.syncDb.close()
    }

    @Test
    fun `unreadable peer head json is skipped while other peers still sync`() = runTest {
        val inner = InMemoryRemoteStorage()
        val devB = createDevice("dev-b")
        inner.putPeer((1L..2L).map(::categoryOp))
        inner.putBytes(
            "devices/web-49521b1ed003/head.json",
            """{"deviceId":"web-49521b1ed003"}""".toByteArray(Charsets.UTF_8),
            "application/json",
        )
        inner.putBytes(
            "devices/dev-corrupt/head.json",
            byteArrayOf(0x00, 0x01, 0x02),
            "application/json",
        )
        val remote = object : SyncRemoteStorage by inner {
            override suspend fun getBytes(relativePath: String): ByteArray? {
                if (relativePath.trim('/') == "devices/web-49521b1ed003/head.json") {
                    throw SyncRemoteException(
                        "GL Drive GET failed (520) for devices/web-49521b1ed003/head.json",
                        520,
                    )
                }
                return inner.getBytes(relativePath)
            }
        }

        val result = devB.engine.syncNow(remote)
        result.pulledOps shouldBe 2
        devB.verifyCategoryAdded(1L)
        devB.verifyCategoryAdded(2L)
        devB.syncDb.getAllPeerCursors().map { it.deviceId } shouldContainExactly listOf("dev-a")
        (devB.preferences.lastSyncAtMs.get() > 0L) shouldBe true

        devB.syncDb.close()
    }

    @Test
    fun `peer head json auth errors still fail the sync`() = runTest {
        val inner = InMemoryRemoteStorage()
        val devB = createDevice("dev-b")
        inner.putPeer((1L..1L).map(::categoryOp))
        inner.putBytes(
            "devices/web-peer/head.json",
            """{"deviceId":"web-peer"}""".toByteArray(Charsets.UTF_8),
            "application/json",
        )

        for (authCode in listOf(401, 403)) {
            val remote = object : SyncRemoteStorage by inner {
                override suspend fun getBytes(relativePath: String): ByteArray? {
                    if (relativePath.trim('/') == "devices/web-peer/head.json") {
                        throw SyncRemoteException(
                            "GL Drive GET failed ($authCode) for devices/web-peer/head.json",
                            authCode,
                        )
                    }
                    return inner.getBytes(relativePath)
                }
            }
            val err = runCatching { devB.engine.syncNow(remote) }.exceptionOrNull()
            (err is SyncRemoteException) shouldBe true
            (err as SyncRemoteException).httpStatus shouldBe authCode
            devB.preferences.lastSyncAtMs.get() shouldBe 0L
        }

        devB.syncDb.close()
    }

    @Test
    fun `local device upload errors still fail the sync`() = runTest {
        val inner = InMemoryRemoteStorage()
        val devA = createDevice("dev-a")
        val mangaA = Manga.create().copy(id = 1L, source = 42L, url = "/m/sakamoto", title = "Sakamoto Days")
        val chA = Chapter.create().copy(
            id = 10L,
            mangaId = 1L,
            url = "/c/7",
            name = "Chapter 7",
            number = "7",
            read = true,
            lastPageRead = 21,
        )
        devA.recorder.recordChapterProgress(mangaA, chA, debounce = false)
        val remote = object : SyncRemoteStorage by inner {
            override suspend fun putBytes(relativePath: String, bytes: ByteArray, contentType: String) {
                throw SyncRemoteException("GL Drive PUT failed (520) for $relativePath", 520)
            }
        }

        val err = runCatching { devA.engine.syncNow(remote) }.exceptionOrNull()
        (err is SyncRemoteException) shouldBe true
        (err as SyncRemoteException).httpStatus shouldBe 520
        devA.preferences.lastSyncAtMs.get() shouldBe 0L

        devA.syncDb.close()
    }

    private suspend fun InMemoryRemoteStorage.putPeer(
        ops: List<SyncOperation>,
        snapshotSeq: Long = 0L,
    ): List<String> {
        val dir = "devices/dev-a"
        val snapshotFile = "snapshot-$snapshotSeq.jsonl.gz".takeIf { snapshotSeq > 0L }
        if (snapshotFile != null) {
            val covered = ops.filter { it.seq <= snapshotSeq }
            putBytes("$dir/$snapshotFile", DeltaCodec.encodeGzipJsonl(covered, json), "application/gzip")
        }
        val opFiles = ops.filter { it.seq > snapshotSeq }.map { op ->
            putBytes("$dir/ops/${op.seq}.jsonl.gz", DeltaCodec.encodeGzipJsonl(listOf(op), json), "application/gzip")
            OpFileEntry(file = "ops/${op.seq}.jsonl.gz", startSeq = op.seq, endSeq = op.seq, count = 1)
        }
        val head = DeviceHead(
            deviceId = "dev-a",
            deviceName = "Pixel 9",
            headSeq = ops.maxOf { it.seq },
            snapshotSeq = snapshotSeq,
            snapshotFile = snapshotFile,
            opFiles = opFiles,
            updatedAt = ops.maxOf { it.seq },
        )
        putBytes("$dir/head.json", json.encodeToString(DeviceHead.serializer(), head).toByteArray(), "application/json")
        return listOfNotNull(snapshotFile).plus(opFiles.map { it.file }).map { "$dir/$it" }
    }

    private fun categoryOp(seq: Long) = SyncOperation(
        opId = "op-$seq",
        deviceId = "dev-a",
        seq = seq,
        timestamp = 1_000L + seq,
        type = SyncOpType.CATEGORY_UPSERT,
        categoryName = "Category $seq",
    )

    private fun DeviceNode.verifyCategoryAdded(seq: Long, times: Int = 1) {
        coVerify(exactly = times) { categoryRepo.insert(match { it.name == "Category $seq" }) }
    }

    @Test
    fun `peer file missing on one sync is applied by the next`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devB = createDevice("dev-b")
        val missing = remote.putPeer((1L..3L).map(::categoryOp))[1]
        val bytes = remote.files.remove(missing)!!

        runCatching { devB.engine.syncNow(remote) }
        devB.verifyCategoryAdded(1L)
        devB.verifyCategoryAdded(3L)

        remote.files[missing] = bytes
        devB.engine.syncNow(remote)
        devB.verifyCategoryAdded(2L)
        devB.verifyCategoryAdded(3L)

        devB.syncDb.close()
    }

    @Test
    fun `peer snapshot unreadable on one sync is applied by the next`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devB = createDevice("dev-b")
        val snapshot = remote.putPeer((1L..3L).map(::categoryOp), snapshotSeq = 2L).first()
        val bytes = remote.files.put(snapshot, byteArrayOf(1, 2, 3, 4))!!

        runCatching { devB.engine.syncNow(remote) }
        devB.verifyCategoryAdded(3L)

        remote.files[snapshot] = bytes
        devB.engine.syncNow(remote)
        devB.verifyCategoryAdded(1L)
        devB.verifyCategoryAdded(2L)
        devB.verifyCategoryAdded(3L)

        devB.syncDb.close()
    }

    @Test
    fun `permanently missing peer file is skipped after the grace period`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devB = createDevice("dev-b")
        remote.files.remove(remote.putPeer((1L..3L).map(::categoryOp))[1])

        repeat(SyncEngine.FAILED_FILE_MIN_ATTEMPTS) {
            val outcome = runCatching { devB.engine.syncNow(remote) }
            (outcome.exceptionOrNull() is SyncIncompleteException) shouldBe true
        }
        devB.verifyCategoryAdded(3L)

        val failed = devB.syncDb.getFailedPeerFiles("dev-a").single()
        failed.attempts shouldBe SyncEngine.FAILED_FILE_MIN_ATTEMPTS
        devB.syncDb.setFailedPeerFiles(
            "dev-a",
            listOf(failed.copy(firstFailedAtMs = failed.firstFailedAtMs - SyncEngine.FAILED_FILE_GRACE_MS)),
        )
        devB.engine.syncNow(remote)
        devB.syncDb.getFailedPeerFiles("dev-a") shouldBe emptyList()

        devB.syncDb.close()
    }

    @Test
    fun `new peer snapshot replaces a missing file`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devB = createDevice("dev-b")
        remote.files.remove(remote.putPeer((1L..3L).map(::categoryOp))[1])
        runCatching { devB.engine.syncNow(remote) }

        remote.putPeer((1L..4L).map(::categoryOp), snapshotSeq = 4L)
        devB.engine.syncNow(remote)
        devB.verifyCategoryAdded(2L)
        devB.syncDb.getFailedPeerFiles("dev-a") shouldBe emptyList()

        devB.syncDb.close()
    }

    @Test
    fun `custom profile encrypts under isolated namespace and retries when passphrase is corrected`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devA = createDevice("dev-a")
        val devB = createDevice("dev-b")

        val vaultCategory = Category(id = 77L, name = "Secret Vault", order = 1L, flags = 0L)
        val secretManga = Manga.create().copy(
            id = 500L,
            source = 123L,
            url = "/secret/1",
            title = "Vault Title",
            favoriteAt = Instant.fromEpochMilliseconds(1_700_000_010_000L),
        )
        val mainManga = Manga.create().copy(
            id = 501L,
            source = 123L,
            url = "/public/1",
            title = "Public Title",
            favoriteAt = Instant.fromEpochMilliseconds(1_700_000_020_000L),
        )

        coEvery { devA.categoryRepo.getAll() } returns listOf(vaultCategory)
        coEvery { devA.mangaRepo.getFavorites() } returns listOf(secretManga, mainManga)
        coEvery { devA.categoryRepo.getCategoriesByMangaIds(any()) } returns mapOf(
            500L to listOf(vaultCategory),
            501L to emptyList(),
        )

        val profileId = "p-vault-1"
        devA.scopeHolder.setProvider {
            SyncProfileScope(
                profileId = profileId,
                displayName = "Vault",
                devicesPrefix = "profiles/$profileId/devices",
                categoryIds = setOf(77L),
                claimedCustomCategoryIds = setOf(77L),
                e2ePassphrase = "correct-horse-battery",
            )
        }

        val pushResult = devA.engine.syncNow(remote)
        pushResult.pushedOps shouldBe 3 // category + favorite + manga categories (public title excluded)
        val snapshotEntry = remote.files.entries.single {
            it.key.startsWith("profiles/$profileId/devices/dev-a/snapshot-") && it.key.endsWith(".jsonl.gz.mse2")
        }
        SyncE2eCipher.isMse2Envelope(snapshotEntry.value) shouldBe true
        // Default namespace untouched
        remote.files.keys.none { it.startsWith("devices/") } shouldBe true

        // Device B attempts pull with WRONG passphrase -> actionable error thrown & cursor MUST NOT advance
        var devBPassphrase: String? = "wrong-passphrase"
        val claimedByDevB = mutableSetOf<Long>()
        devB.scopeHolder.setProvider {
            SyncProfileScope(
                profileId = profileId,
                displayName = "Vault",
                devicesPrefix = "profiles/$profileId/devices",
                categoryIds = claimedByDevB.toSet(),
                claimedCustomCategoryIds = claimedByDevB.toSet(),
                e2ePassphrase = devBPassphrase,
            )
        }
        devB.scopeHolder.setOnCategoriesPulled { pulledProfileId, ids ->
            if (pulledProfileId == profileId) claimedByDevB += ids
        }
        devB.keepCategories(nextId = 88L)

        val failedPull = runCatching { devB.engine.syncNow(remote) }
        (failedPull.exceptionOrNull() is mihon.sync.crypto.E2ePassphraseRequiredException) shouldBe true
        devB.syncDb.getPeerCursor("$profileId:dev-a") shouldBe null

        // Device B sets the correct passphrase -> decrypts, applies, claims category 88L, and advances cursor
        devBPassphrase = "correct-horse-battery"
        val okPull = devB.engine.syncNow(remote)
        okPull.pulledOps shouldBe 3
        devB.syncDb.getPeerCursor("$profileId:dev-a")?.lastSeq shouldBe 1L
        claimedByDevB shouldContainExactly listOf(88L)

        devA.syncDb.close()
        devB.syncDb.close()
    }

    @Test
    fun `unreadable configured E2E passphrase fails closed without uploading plaintext`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devA = createDevice("dev-a")
        val profileId = "p-vault-keystore-lost"
        devA.scopeHolder.setProvider {
            SyncProfileScope(
                profileId = profileId,
                displayName = "Vault",
                devicesPrefix = "profiles/$profileId/devices",
                categoryIds = setOf(77L),
                claimedCustomCategoryIds = setOf(77L),
                e2ePassphrase = null,
                e2eConfigured = true,
            )
        }

        val outcome = runCatching { devA.engine.syncNow(remote) }
        (outcome.exceptionOrNull() is mihon.sync.crypto.E2ePassphraseRequiredException) shouldBe true
        remote.files.isEmpty() shouldBe true
        devA.syncDb.getMeta("profile:$profileId:head_seq") shouldBe null

        devA.syncDb.close()
    }

    @Test
    fun `custom profile propagates unfavorite, chapter reset, and history deletion to peers`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devA = createDevice("dev-a")

        val vaultCategory = Category(id = 77L, name = "Secret Vault", order = 1L, flags = 0L)
        val secretManga = Manga.create().copy(
            id = 500L,
            source = 123L,
            url = "/secret/1",
            title = "Vault Title",
            favoriteAt = Instant.fromEpochMilliseconds(1_700_000_010_000L),
        )
        val ch1 = Chapter.create().copy(
            id = 600L,
            mangaId = 500L,
            url = "/secret/1/ch1",
            name = "Ch 1",
            read = true,
            bookmark = true,
            lastPageRead = 12,
        )

        var isFav = true
        var isRead = true
        coEvery { devA.categoryRepo.getAll() } returns listOf(vaultCategory)
        coEvery { devA.mangaRepo.getFavorites() } answers { if (isFav) listOf(secretManga) else emptyList() }
        coEvery { devA.categoryRepo.getCategoriesByMangaIds(any()) } returns mapOf(500L to listOf(vaultCategory))
        coEvery { devA.chapterRepo.getChaptersByMangaIds(any()) } answers {
            mapOf(500L to listOf(ch1.copy(read = isRead, bookmark = isRead, lastPageRead = if (isRead) 12 else 0)))
        }

        val profileId = "p-vault-rem"
        devA.scopeHolder.setProvider {
            SyncProfileScope(
                profileId = profileId,
                displayName = "Vault",
                devicesPrefix = "profiles/$profileId/devices",
                categoryIds = setOf(77L),
                claimedCustomCategoryIds = setOf(77L),
                e2ePassphrase = "vault-pass",
            )
        }

        // Initial custom sync records secretManga as belonging to p-vault-rem
        devA.engine.syncNow(remote)

        // User unfavorites secretManga, resets ch1 to unread, and deletes history
        isFav = false
        isRead = false
        devA.recorder.recordMangaFavorite(secretManga, favorite = false, favoriteAtMs = null)
        devA.recorder.recordChapterProgress(
            secretManga,
            ch1.copy(read = false, bookmark = false, lastPageRead = 0),
            debounce = false,
        )
        devA.recorder.recordHistoryDelete(secretManga, ch1)
        devA.recorder.flushPending()

        devA.engine.syncNow(remote)

        val latestSnap = remote.files.entries
            .filter { it.key.startsWith("profiles/$profileId/devices/dev-a/snapshot-") && it.key.endsWith(".mse2") }
            .maxBy { it.key }
        val decrypted = SyncE2eCipher.decrypt("vault-pass", latestSnap.value)
        val ops = DeltaCodec.decodeGzipJsonl(decrypted, json)

        ops.any {
            it.type == mihon.sync.model.SyncOpType.MANGA_FAVORITE && it.favorite == false &&
                it.manga?.url == "/secret/1"
        } shouldBe true
        ops.any {
            it.type == mihon.sync.model.SyncOpType.CHAPTER_PROGRESS &&
                it.read == false &&
                it.bookmark == false &&
                it.chapter?.url == "/secret/1/ch1"
        } shouldBe true
        ops.any {
            it.type == mihon.sync.model.SyncOpType.HISTORY_DELETE && it.manga?.url == "/secret/1"
        } shouldBe true

        devA.syncDb.close()
    }

    @Test
    fun `default profile sync excludes custom profile categories, favorites, and unfavorited private tombstones`() =
        runTest {
            val remote = InMemoryRemoteStorage()
            val devA = createDevice("dev-a")

            val publicCat = Category(id = 10L, name = "Action", order = 0L, flags = 0L)
            val privateCat = Category(id = 99L, name = "Private NSFW", order = 1L, flags = 0L)
            val publicManga = Manga.create().copy(
                id = 1L,
                source = 50L,
                url = "/pub",
                title = "Public Manga",
                favoriteAt = Instant.fromEpochMilliseconds(1_700_000_001_000L),
            )
            val privateManga = Manga.create().copy(
                id = 2L,
                source = 50L,
                url = "/priv",
                title = "Private Manga",
                favoriteAt = Instant.fromEpochMilliseconds(1_700_000_002_000L),
            )
            val unfavoritedPrivateManga = Manga.create().copy(
                id = 3L,
                source = 50L,
                url = "/priv-unfav",
                title = "Unfavorited Private",
                favoriteAt = null,
            )

            coEvery { devA.categoryRepo.getAll() } returns listOf(publicCat, privateCat)
            coEvery { devA.mangaRepo.getFavorites() } returns listOf(publicManga, privateManga)
            coEvery { devA.mangaRepo.getMangaByUrlAndSourceId("/priv-unfav", 50L) } returns unfavoritedPrivateManga
            coEvery { devA.categoryRepo.getCategoriesByMangaIds(any()) } answers {
                val ids = firstArg<List<Long>>()
                buildMap {
                    if (1L in ids) put(1L, listOf(publicCat))
                    if (2L in ids) put(2L, listOf(privateCat))
                    if (3L in ids) put(3L, listOf(privateCat))
                }
            }

            devA.scopeHolder.setProvider {
                SyncProfileScope(
                    profileId = SyncProfileScope.DEFAULT_PROFILE_ID,
                    displayName = "Main",
                    devicesPrefix = "devices",
                    claimedCustomCategoryIds = setOf(99L),
                )
            }

            // Enqueue unfavorite tombstone + history delete for a private manga that already left favorites
            devA.recorder.recordMangaFavorite(unfavoritedPrivateManga, favorite = false, favoriteAtMs = null)
            devA.recorder.recordHistoryDelete(unfavoritedPrivateManga, chapter = null)
            devA.recorder.flushPending()

            devA.engine.syncNow(remote)

            val uploadedOps = remote.files.entries
                .filter { it.key.endsWith(".jsonl.gz") }
                .flatMap { DeltaCodec.decodeGzipJsonl(it.value, json) }

            uploadedOps.any { it.manga?.url == "/pub" } shouldBe true
            uploadedOps.none { it.manga?.url == "/priv" } shouldBe true
            uploadedOps.none { it.manga?.url == "/priv-unfav" } shouldBe true
            uploadedOps.none { it.categoryName == "Private NSFW" } shouldBe true
            uploadedOps.none { it.categoryNames?.contains("Private NSFW") == true } shouldBe true

            devA.syncDb.close()
        }

    @Test
    fun `pulling categories from one profile does not mutate flags of another profile category`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devA = createDevice("dev-a")
        val devB = createDevice("dev-b")

        val sharedNameCatOnA = Category(id = 10L, name = "Vault", order = 0L, flags = 999L)
        coEvery { devA.categoryRepo.getAll() } returns listOf(sharedNameCatOnA)
        devA.scopeHolder.setProvider {
            SyncProfileScope(
                profileId = "p-a",
                displayName = "Profile A",
                devicesPrefix = "profiles/p-a/devices",
                categoryIds = setOf(10L),
                claimedCustomCategoryIds = setOf(10L),
            )
        }
        devA.engine.syncNow(remote)

        // On Device B, category "Vault" (id = 55L) is owned by ANOTHER custom profile (not p-a)
        coEvery { devB.categoryRepo.getAll() } returns
            listOf(Category(id = 55L, name = "Vault", order = 0L, flags = 1L))
        devB.scopeHolder.setProvider {
            SyncProfileScope(
                profileId = "p-a",
                displayName = "Profile A",
                devicesPrefix = "profiles/p-a/devices",
                categoryIds = setOf(11L),
                claimedCustomCategoryIds = setOf(11L, 55L),
            )
        }
        devB.engine.syncNow(remote)

        coVerify(exactly = 0) { devB.categoryRepo.updateFlags(55L, any()) }
        coVerify(exactly = 0) { devB.categoryRepo.delete(55L) }

        devA.syncDb.close()
        devB.syncDb.close()
    }

    @Test
    fun `clearing E2E skips pre-disable encrypted snapshots while flagging newer ones`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devA = createDevice("dev-a")
        val devB = createDevice("dev-b")
        val profileId = "p-clear-e2e"

        val vaultCat = Category(id = 77L, name = "Vault", order = 1L, flags = 0L)
        coEvery { devA.categoryRepo.getAll() } returns listOf(vaultCat)
        devA.scopeHolder.setProvider {
            SyncProfileScope(
                profileId = profileId,
                displayName = "Vault",
                devicesPrefix = "profiles/$profileId/devices",
                categoryIds = setOf(77L),
                claimedCustomCategoryIds = setOf(77L),
                e2ePassphrase = "old-passphrase",
            )
        }
        devA.engine.syncNow(remote)
        val disabledAtMs = System.currentTimeMillis() + 60_000L

        // Device B explicitly disabled E2E AFTER Device A's old encrypted snapshot -> skips cleanly & advances cursor
        devB.scopeHolder.setProvider {
            SyncProfileScope(
                profileId = profileId,
                displayName = "Vault",
                devicesPrefix = "profiles/$profileId/devices",
                categoryIds = setOf(88L),
                claimedCustomCategoryIds = setOf(88L),
                e2ePassphrase = null,
                e2eConfigured = false,
                e2eDisabledAtMs = disabledAtMs,
            )
        }
        val result = devB.engine.syncNow(remote)
        result.pulledOps shouldBe 0
        devB.syncDb.getPeerCursor("$profileId:dev-a")?.lastSeq shouldBe 1L

        // Unchanged custom profile on Device A skips redundant re-upload (0 bytes wasted)
        val noOpPush = devA.engine.syncNow(remote)
        noOpPush.pushedOps shouldBe 0

        // Now Device A has a real change and publishes a NEW encrypted snapshot AFTER disabledAtMs -> Device B must report an actionable error
        coEvery { devA.categoryRepo.getAll() } returns listOf(vaultCat.copy(flags = 2L))
        devA.engine.syncNow(remote)
        val headPath = "profiles/$profileId/devices/dev-a/head.json"
        val updatedHead = json.decodeFromString(
            DeviceHead.serializer(),
            remote.files[headPath]!!.toString(Charsets.UTF_8),
        ).copy(updatedAt = disabledAtMs + 10_000L)
        remote.putBytes(
            headPath,
            json.encodeToString(DeviceHead.serializer(), updatedHead).toByteArray(Charsets.UTF_8),
            "application/json",
        )

        val outcome = runCatching { devB.engine.syncNow(remote) }
        (outcome.exceptionOrNull() is mihon.sync.crypto.E2ePassphraseRequiredException) shouldBe true
        devB.syncDb.getPeerCursor("$profileId:dev-a")?.lastSeq shouldBe 1L

        devA.syncDb.close()
        devB.syncDb.close()
    }

    @Test
    fun `installed extensions reach peers and stay current without pending changes`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devA = createDevice("dev-a")
        val devB = createDevice("dev-b")

        devA.installedExtensions.read = { listOf(syncedExtension(2), syncedExtension(1)) }
        devA.recorder.recordCategoryUpsert("Reading")
        devA.engine.syncNow(remote)
        devB.engine.syncNow(remote)
        devB.syncDb.getPeerInstalledExtensions() shouldBe
            mapOf("dev-a" to listOf(syncedExtension(1), syncedExtension(2)))

        val firstHead = remote.head("dev-a")
        devA.engine.hasUnpublishedExtensions() shouldBe false
        devA.installedExtensions.read = { listOf(syncedExtension(3)) }
        devA.engine.hasUnpublishedExtensions() shouldBe true
        devA.engine.syncNow(remote).pushedOps shouldBe 0
        devA.engine.hasUnpublishedExtensions() shouldBe false
        val secondHead = remote.head("dev-a")
        secondHead.copy(updatedAt = 0L, installedExtensions = null) shouldBe
            firstHead.copy(updatedAt = 0L, installedExtensions = null)
        devB.engine.syncNow(remote).pulledOps shouldBe 0
        devB.syncDb.getPeerInstalledExtensions() shouldBe mapOf("dev-a" to listOf(syncedExtension(3)))

        val writesBefore = remote.writtenPaths.size
        devA.engine.syncNow(remote)
        remote.writtenPaths.size shouldBe writesBefore

        devA.syncDb.close()
        devB.syncDb.close()
    }

    @Test
    fun `unreadable installed extensions neither stop the push nor clear the published list`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devA = createDevice("dev-a")

        devA.installedExtensions.read = { listOf(syncedExtension(1)) }
        devA.recorder.recordCategoryUpsert("Reading")
        devA.engine.syncNow(remote)

        devA.installedExtensions.read = { error("package manager died") }
        devA.recorder.recordCategoryUpsert("Finished")
        devA.engine.syncNow(remote).pushedOps shouldBe 1
        remote.head("dev-a").installedExtensions shouldBe listOf(syncedExtension(1))

        devA.syncDb.close()
    }

    @Test
    fun `peer extensions are kept while its head is unreadable and dropped once it is gone`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devA = createDevice("dev-a")
        val devB = createDevice("dev-b")

        devA.installedExtensions.read = { listOf(syncedExtension(1)) }
        devA.recorder.recordCategoryUpsert("Reading")
        devA.engine.syncNow(remote)
        devB.engine.syncNow(remote)

        remote.putBytes("devices/dev-a/head.json", byteArrayOf(0x01), "application/json")
        devB.engine.syncNow(remote)
        devB.syncDb.getPeerInstalledExtensions().keys shouldBe setOf("dev-a")

        remote.files.keys.removeIf { it.startsWith("devices/dev-a/") }
        devB.engine.syncNow(remote)
        devB.syncDb.getPeerInstalledExtensions() shouldBe emptyMap()

        devA.syncDb.close()
        devB.syncDb.close()
    }

    @Test
    fun `custom profile heads never carry installed extensions`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devA = createDevice("dev-a")

        devA.installedExtensions.read = { listOf(syncedExtension(1)) }
        coEvery { devA.categoryRepo.getAll() } returns
            listOf(Category(id = 77L, name = "Vault", order = 1L, flags = 0L))
        devA.scopeHolder.setProvider {
            SyncProfileScope(
                profileId = "p-a",
                displayName = "Vault",
                devicesPrefix = "profiles/p-a/devices",
                categoryIds = setOf(77L),
                claimedCustomCategoryIds = setOf(77L),
            )
        }
        devA.engine.syncNow(remote)
        remote.head("dev-a", root = "profiles/p-a/devices").installedExtensions shouldBe null

        devA.syncDb.close()
    }

    @Test
    fun `pullPeers holds peer cursor when an op fails to apply and retries cleanly on next sync`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devA = createDevice("dev-a")
        val devB = createDevice("dev-b")

        val op = SyncOperation(
            opId = "cat-op-1",
            deviceId = "dev-a",
            seq = 1,
            timestamp = 10_000L,
            type = SyncOpType.CATEGORY_UPSERT,
            categoryName = "RetryMe",
        )
        remote.putBytes(
            "devices/dev-a/ops/00000001-00000001.jsonl.gz",
            DeltaCodec.encodeGzipJsonl(listOf(op), json),
            "application/gzip",
        )
        val head = DeviceHead(
            deviceId = "dev-a",
            deviceName = "Device dev-a",
            headSeq = 1L,
            snapshotSeq = 0L,
            opFiles = listOf(OpFileEntry("ops/00000001-00000001.jsonl.gz", 1L, 1L, 1)),
            updatedAt = 10_000L,
        )
        remote.putBytes(
            "devices/dev-a/head.json",
            json.encodeToString(DeviceHead.serializer(), head).toByteArray(Charsets.UTF_8),
            "application/json",
        )

        var shouldFail = true
        coEvery { devB.categoryRepo.getAll() } returns emptyList()
        coEvery { devB.categoryRepo.insert(any()) } answers {
            if (shouldFail) throw IllegalStateException("temporary sqlite lock")
            99L
        }

        val firstAttempt = runCatching { devB.engine.syncNow(remote) }
        (firstAttempt.exceptionOrNull() is SyncIncompleteException) shouldBe true
        // Peer cursor must NOT advance past seq 1 while an op failed to apply.
        devB.syncDb.getPeerCursor("dev-a") shouldBe null

        shouldFail = false
        val secondAttempt = devB.engine.syncNow(remote)
        secondAttempt.pulledOps shouldBe 1
        devB.syncDb.getPeerCursor("dev-a")?.lastSeq shouldBe 1L

        devA.syncDb.close()
        devB.syncDb.close()
    }

    @Test
    fun `syncNow honors pinned scopeOverride even after profileScopeHolder auto-locks back to Default`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devA = createDevice("dev-a")
        val profileId = "vault_bg"
        val vaultCat = Category(id = 55L, name = "SecretVault", order = 0L, flags = 0L)
        coEvery { devA.categoryRepo.getAll() } returns listOf(vaultCat)

        val capturedVaultScope = SyncProfileScope(
            profileId = profileId,
            displayName = "Vault",
            devicesPrefix = "profiles/$profileId/devices",
            categoryIds = setOf(55L),
            claimedCustomCategoryIds = setOf(55L),
            e2ePassphrase = "vault-secret-pass",
            e2eConfigured = true,
        )
        // Simulate auto-lock snapping profileScopeHolder back to Default before sync runs.
        devA.scopeHolder.setProvider {
            SyncProfileScope.DEFAULT.copy(claimedCustomCategoryIds = setOf(55L))
        }

        val result = devA.engine.syncNow(storageOverride = remote, scopeOverride = capturedVaultScope)
        result.pushedOps shouldBe 1
        // Snapshot must land under the encrypted vault prefix, never under Default devices/.
        (remote.files["profiles/$profileId/devices/dev-a/head.json"] != null) shouldBe true
        (remote.files["devices/dev-a/head.json"] == null) shouldBe true

        devA.syncDb.close()
    }

    private fun vaultScope(profileId: String, passphrase: String?, disabledAtMs: Long? = null) = SyncProfileScope(
        profileId = profileId,
        displayName = "Vault",
        devicesPrefix = "profiles/$profileId/devices",
        e2ePassphrase = passphrase,
        e2eDisabledAtMs = disabledAtMs,
        isNsfwVault = true,
        isHidden = true,
    )

    @Test
    fun `an encrypted profile can be found by passphrase until its encryption is turned off`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devA = createDevice("dev-a")
        val directory = PrivateProfileDirectory(remote)
        val infoPath = "profiles/vault_1/profile.json.mse2"
        coEvery { devA.categoryRepo.getAll() } returns emptyList()

        devA.engine.syncNow(remote, vaultScope("vault_1", "first"))
        devA.engine.syncNow(remote, vaultScope("vault_1", "first"))
        remote.writtenPaths.count { it == infoPath } shouldBe 1
        directory.find("wrong") shouldBe emptyList()
        directory.find("first") shouldBe listOf(PrivateProfileInfo("vault_1", "Vault", true, true))

        devA.engine.syncNow(remote, vaultScope("vault_1", "second"))
        directory.find("first") shouldBe emptyList()
        directory.find("second").map { it.profileId } shouldBe listOf("vault_1")

        devA.engine.syncNow(remote, vaultScope("vault_1", null, disabledAtMs = 1L))
        remote.files.containsKey(infoPath) shouldBe false

        devA.syncDb.close()
    }

    @Test
    fun `a profile that was never encrypted is not announced`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devA = createDevice("dev-a")
        coEvery { devA.categoryRepo.getAll() } returns emptyList()

        devA.engine.syncNow(remote, vaultScope("vault_1", null))
        remote.files.keys.none { it.endsWith("profile.json.mse2") } shouldBe true

        devA.syncDb.close()
    }

    @Test
    fun `a private title pulled without a category stays in its profile`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devB = createDevice("dev-b")
        val manga = Manga.create().copy(
            id = 700L,
            source = 123L,
            url = "/secret/1",
            title = "Vault Title",
            favoriteAt = Instant.fromEpochMilliseconds(10_000L),
        )
        val op = SyncOperation(
            opId = "fav-1",
            deviceId = "web",
            seq = 1,
            timestamp = 10_000L,
            type = SyncOpType.MANGA_FAVORITE,
            manga = SyncMangaRef(source = 123L, url = "/secret/1"),
            favorite = true,
        )
        val snapshot = "snapshot-00000001.jsonl.gz.mse2"
        remote.putBytes(
            "profiles/vault_1/devices/web/$snapshot",
            SyncE2eCipher.encrypt("pass", DeltaCodec.encodeGzipJsonl(listOf(op), json)),
            "application/octet-stream",
        )
        val head = DeviceHead(
            deviceId = "web",
            deviceName = "Web",
            headSeq = 1L,
            snapshotSeq = 1L,
            snapshotFile = snapshot,
            updatedAt = 10_000L,
        )
        remote.putBytes(
            "profiles/vault_1/devices/web/head.json",
            json.encodeToString(DeviceHead.serializer(), head).toByteArray(Charsets.UTF_8),
            "application/json",
        )

        // Main already has a category with the profile's name, and it must stay Main's.
        val categories = devB.keepCategories(
            Category(id = 1L, name = "Vault", order = 0L, flags = 0L),
            nextId = 2L,
        )
        coEvery { devB.categoryRepo.getCategoriesByMangaIds(any()) } returns emptyMap()
        coEvery { devB.mangaRepo.getMangaByUrlAndSourceId("/secret/1", 123L) } returns manga
        coEvery { devB.mangaRepo.getFavorites() } returns emptyList()
        val claimed = mutableSetOf<Long>()
        devB.scopeHolder.setOnCategoriesPulled { _, ids -> claimed += ids }

        devB.engine.syncNow(remote, vaultScope("vault_1", "pass"))

        categories.map { it.name } shouldBe listOf("Vault", "Vault 2")
        claimed shouldBe setOf(2L)
        coVerify { devB.mangaRepo.setMangaCategories(700L, listOf(2L)) }

        devB.syncDb.close()
    }

    @Test
    fun `profile info written by the web app can be read`() = runTest {
        val remote = InMemoryRemoteStorage()
        val fromWeb = "TVNFMnv4dPMqIeWR2G6r5evZfgZqzJt2F/X4MEE37ldBT5qW/D/N6JHlxAI1/1gy563BvjhvZYaLDqeeT9AQzm3UqEaD" +
            "q/CaIxOzMv81aHSPYeylRnYqgb/HzsdgVn9kcOFbwzj1Ncd29wUOxin1R2XuFNtm8XorVAusmTY6YNj8jlRMaNJN7NRRt5/p5ZEA" +
            "l5S0iPgbzw=="
        remote.files["profiles/prof_vault_1/profile.json.mse2"] = Base64.getDecoder().decode(fromWeb)

        PrivateProfileDirectory(remote).find("open sesame") shouldBe
            listOf(PrivateProfileInfo("prof_vault_1", "Vault", isNsfwVault = true, isHidden = true))
    }

    @Test
    fun `clearing a profile's cursors leaves other profiles alone`() = runTest {
        val devA = createDevice("dev-a")
        listOf("vault_1:web", "vaultX1:web", "web").forEach { devA.syncDb.setPeerCursor(it, 5L, 5L, 5L) }

        devA.syncDb.clearProfilePeerCursors("vault_1")

        devA.syncDb.getAllPeerCursors().map { it.deviceId }.toSet() shouldBe setOf("vaultX1:web", "web")
        devA.syncDb.close()
    }

    /** Backs the category repository with a list that inserts add to. */
    private fun DeviceNode.keepCategories(vararg initial: Category, nextId: Long): MutableList<Category> {
        val categories = initial.toMutableList()
        var id = nextId
        fun add(new: NewCategory) {
            categories += Category(id = id++, name = new.name, order = categories.size.toLong(), flags = new.flags)
        }
        coEvery { categoryRepo.getAll() } answers { categories.toList() }
        coEvery { categoryRepo.insert(any()) } answers { add(firstArg()) }
        coEvery { categoryRepo.insertAll(any()) } answers { firstArg<List<NewCategory>>().forEach(::add) }
        return categories
    }

    @Test
    fun `a private category never takes over a Main category with the same name`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devA = createDevice("dev-a")
        val devB = createDevice("dev-b")
        val manga = Manga.create().copy(
            id = 700L,
            source = 123L,
            url = "/secret/1",
            title = "Vault Title",
            favoriteAt = Instant.fromEpochMilliseconds(10_000L),
        )
        val privateReading = Category(id = 5L, name = "Reading", order = 0L, flags = 3L)
        coEvery { devA.categoryRepo.getAll() } returns listOf(privateReading)
        coEvery { devA.mangaRepo.getFavorites() } returns listOf(manga)
        coEvery { devA.categoryRepo.getCategoriesByMangaIds(any()) } returns mapOf(700L to listOf(privateReading))
        devA.engine.syncNow(remote, vaultScope("vault_1", "pass").copy(categoryIds = setOf(5L)))

        val categories = devB.keepCategories(Category(id = 1L, name = "Reading", order = 0L, flags = 0L), nextId = 2L)
        coEvery { devB.mangaRepo.getMangaByUrlAndSourceId("/secret/1", 123L) } returns manga
        coEvery { devB.mangaRepo.getFavorites() } returns listOf(manga)
        coEvery { devB.categoryRepo.getCategoriesByMangaIds(any()) } answers { mapOf(700L to categories.drop(1)) }
        val claimed = mutableSetOf<Long>()
        devB.scopeHolder.setProvider { vaultScope("vault_1", "pass").copy(categoryIds = claimed.toSet()) }
        devB.scopeHolder.setOnCategoriesPulled { _, ids -> claimed += ids }

        devB.engine.syncNow(remote)

        categories.map { it.name } shouldBe listOf("Reading", "Reading 2")
        claimed shouldBe setOf(2L)
        coVerify { devB.mangaRepo.setMangaCategories(700L, listOf(2L)) }
        coVerify { devB.categoryRepo.updateFlags(2L, 3L) }
        coVerify(exactly = 0) { devB.categoryRepo.updateFlags(1L, any()) }

        // The local name stays on this device.
        val uploaded = remote.files.entries.single { it.key.startsWith("profiles/vault_1/devices/dev-b/snapshot-") }
        val ops = DeltaCodec.decodeGzipJsonl(SyncE2eCipher.decrypt("pass", uploaded.value), json)
        ops.flatMap { listOfNotNull(it.categoryName) + it.categoryNames.orEmpty() }.toSet() shouldBe setOf("Reading")

        // A device read again from the start keeps using the same local category.
        devB.engine.prepareProfileReturn("vault_1") shouldBe setOf(2L)
        devB.engine.syncNow(remote)
        categories.map { it.name } shouldBe listOf("Reading", "Reading 2")
        claimed shouldBe setOf(2L)

        devA.syncDb.close()
        devB.syncDb.close()
    }

    private fun categoryOp(type: SyncOpType, name: String) = SyncOperation(
        opId = "$type-$name",
        deviceId = "dev-a",
        seq = 1L,
        timestamp = 10_000L,
        type = type,
        categoryName = name,
    )

    private suspend fun InMemoryRemoteStorage.putVaultSnapshot(seq: Long, vararg ops: SyncOperation) {
        val dir = "profiles/vault_1/devices/dev-a"
        val snapshot = "snapshot-$seq.jsonl.gz.mse2"
        val head = DeviceHead(
            deviceId = "dev-a",
            deviceName = "Device dev-a",
            headSeq = seq,
            snapshotSeq = seq,
            snapshotFile = snapshot,
            updatedAt = seq,
        )
        val bytes = SyncE2eCipher.encrypt(
            "pass",
            DeltaCodec.encodeGzipJsonl(ops.map { it.copy(seq = seq) }, json),
        )
        putBytes("$dir/$snapshot", bytes, "application/octet-stream")
        putBytes(
            "$dir/head.json",
            json.encodeToString(DeviceHead.serializer(), head).toByteArray(Charsets.UTF_8),
            "application/json",
        )
    }

    @Test
    fun `deleting a private category elsewhere keeps the Main category with the same name`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devB = createDevice("dev-b")
        remote.putVaultSnapshot(1L, categoryOp(SyncOpType.CATEGORY_DELETE, "Reading"))
        val categories = devB.keepCategories(Category(id = 1L, name = "Reading", order = 0L, flags = 0L), nextId = 2L)

        devB.engine.syncNow(remote, vaultScope("vault_1", "pass"))

        categories.map { it.name } shouldBe listOf("Reading")
        coVerify(exactly = 0) { devB.categoryRepo.delete(any()) }

        devB.syncDb.close()
    }

    @Test
    fun `a delete never hits the local name of another private category`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devB = createDevice("dev-b")
        val categories = devB.keepCategories(Category(id = 1L, name = "Reading", order = 0L, flags = 0L), nextId = 2L)
        val claimed = mutableSetOf<Long>()
        devB.scopeHolder.setProvider { vaultScope("vault_1", "pass").copy(categoryIds = claimed.toSet()) }
        devB.scopeHolder.setOnCategoriesPulled { _, ids -> claimed += ids }

        remote.putVaultSnapshot(1L, categoryOp(SyncOpType.CATEGORY_UPSERT, "Reading"))
        devB.engine.syncNow(remote)
        remote.putVaultSnapshot(2L, categoryOp(SyncOpType.CATEGORY_DELETE, "Reading 2"))
        devB.engine.syncNow(remote)

        categories.map { it.name } shouldBe listOf("Reading", "Reading 2")
        coVerify(exactly = 0) { devB.categoryRepo.delete(any()) }

        devB.syncDb.close()
    }

    @Test
    fun `a returning profile does not claim a new category that reuses an old name`() = runTest {
        val remote = InMemoryRemoteStorage()
        val devB = createDevice("dev-b")
        val categories = devB.keepCategories(nextId = 5L)
        remote.putVaultSnapshot(1L, categoryOp(SyncOpType.CATEGORY_UPSERT, "Reading"))
        devB.engine.syncNow(remote, vaultScope("vault_1", "pass"))
        devB.engine.prepareProfileReturn("vault_1") shouldBe setOf(5L)

        categories.clear()
        categories += Category(id = 6L, name = "Reading", order = 0L, flags = 0L)
        devB.engine.prepareProfileReturn("vault_1") shouldBe emptySet()

        // SQLite may also reuse the deleted category's ID.
        categories[0] = categories[0].copy(id = 5L)
        devB.recorder.recordCategoryDelete("Reading")
        devB.engine.prepareProfileReturn("vault_1") shouldBe emptySet()

        devB.syncDb.close()
    }
}
