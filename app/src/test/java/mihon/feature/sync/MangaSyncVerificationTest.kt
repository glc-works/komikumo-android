package mihon.feature.sync

import android.content.Context
import eu.kanade.tachiyomi.data.track.BaseTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mihon.feature.profile.ProfileAuthPolicy
import mihon.feature.profile.ProfileConfig
import mihon.feature.profile.ProfileManager
import mihon.feature.profile.ProfileRegistry
import mihon.feature.profile.ProfileState
import mihon.feature.tracking.TrackerSyncOutbox
import mihon.sync.config.SyncPreferences
import mihon.sync.db.MangaCloudSyncSnapshot
import mihon.sync.engine.SyncCoordinator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.track.model.Track
import tachiyomi.domain.track.repository.TrackRepository

class MangaSyncVerificationTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    @Test
    fun `classifyTrackerState accurately distinguishes matched, behind, ahead, pending, and logged out`() {
        assertEquals(
            TrackerMatchState.MATCHED,
            MangaSyncVerificationService.classifyTrackerState(
                120.0,
                120.0,
                isLoggedIn = true,
                hasPendingOutbox = false,
            ),
        )
        assertEquals(
            TrackerMatchState.TRACKER_BEHIND,
            MangaSyncVerificationService.classifyTrackerState(
                125.0,
                120.0,
                isLoggedIn = true,
                hasPendingOutbox = false,
            ),
        )
        assertEquals(
            TrackerMatchState.TRACKER_AHEAD,
            MangaSyncVerificationService.classifyTrackerState(
                118.0,
                125.0,
                isLoggedIn = true,
                hasPendingOutbox = false,
            ),
        )
        assertEquals(
            TrackerMatchState.PENDING_RETRY,
            MangaSyncVerificationService.classifyTrackerState(125.0, 120.0, isLoggedIn = true, hasPendingOutbox = true),
        )
        assertEquals(
            TrackerMatchState.NOT_LOGGED_IN,
            MangaSyncVerificationService.classifyTrackerState(
                125.0,
                120.0,
                isLoggedIn = false,
                hasPendingOutbox = false,
            ),
        )
    }

    @Test
    fun `pullFromTrackerToLocal marks only unread chapters up to tracker chapter`() = runTest {
        val context = mockk<Context>(relaxed = true)
        val syncPrefs = SyncPreferences(InMemoryPreferenceStore())
        val syncCoordinator = mockk<SyncCoordinator>(relaxed = true)
        val profileManager = mockk<ProfileManager>(relaxed = true)
        val mangaRepo = mockk<MangaRepository>(relaxed = true)
        val catRepo = mockk<CategoryRepository>(relaxed = true)
        val chRepo = mockk<ChapterRepository>(relaxed = true)
        val trackRepo = mockk<TrackRepository>(relaxed = true)
        val trackerManager = mockk<TrackerManager>(relaxed = true)
        val outbox = TrackerSyncOutbox(InMemoryPreferenceStore(), json)

        val chapters = listOf(
            Chapter.create().copy(id = 1L, mangaId = 10L, number = "1", read = true),
            Chapter.create().copy(id = 2L, mangaId = 10L, number = "2", read = false),
            Chapter.create().copy(id = 3L, mangaId = 10L, number = "3", read = false),
            Chapter.create().copy(id = 4L, mangaId = 10L, number = "4", read = false),
            Chapter.create().copy(id = 5L, mangaId = 10L, number = Chapter.NAN, read = false),
        )
        coEvery { chRepo.getChapterByMangaId(10L) } returns chapters
        val updateSlot = slot<List<ChapterUpdate>>()
        coEvery { chRepo.updateAll(capture(updateSlot)) } returns Unit

        val service = MangaSyncVerificationService(
            context = context,
            syncPreferences = syncPrefs,
            syncCoordinator = syncCoordinator,
            profileManager = profileManager,
            mangaRepository = mangaRepo,
            categoryRepository = catRepo,
            chapterRepository = chRepo,
            trackRepository = trackRepo,
            trackerManager = trackerManager,
            trackerSyncOutbox = outbox,
        )

        val marked = service.pullFromTrackerToLocal(mangaId = 10L, targetChapter = 3.0)
        assertEquals(2, marked)
        assertEquals(listOf(2L, 3L), updateSlot.captured.map { it.id })
        coVerify(exactly = 1) { chRepo.updateAll(any()) }
    }

    @Test
    fun `CloudTrackerBridge enqueues delta only for active profile visible manga with higher read chapter`() = runTest {
        val context = mockk<Context>(relaxed = true)
        val syncPrefs = SyncPreferences(InMemoryPreferenceStore())
        val syncCoordinator = mockk<SyncCoordinator>(relaxed = true)
        val profileManager = mockk<ProfileManager>(relaxed = true)
        val catRepo = mockk<CategoryRepository>(relaxed = true)
        val chRepo = mockk<ChapterRepository>(relaxed = true)
        val trackRepo = mockk<TrackRepository>(relaxed = true)
        val trackerManager = mockk<TrackerManager>(relaxed = true)
        val outbox = TrackerSyncOutbox(InMemoryPreferenceStore(), json)

        val defaultProfile = ProfileConfig.defaultProfile()
        val vaultProfile = ProfileConfig(
            profileId = "vault-1",
            displayName = "Private",
            authPolicy = ProfileAuthPolicy.APP_PIN,
            categoryIds = setOf(99L),
        )
        every { profileManager.state } returns MutableStateFlow(
            ProfileState(
                registry = ProfileRegistry(listOf(defaultProfile, vaultProfile)),
                activeProfileId = "default",
            ),
        )

        val aniList = mockk<BaseTracker>(relaxed = true)
        every { aniList.id } returns 2L
        every { aniList.name } returns "AniList"
        every { aniList.isLoggedIn } returns true
        every { trackerManager.get(2L) } returns aniList

        // Manga 1: visible in default profile, local Ch 15 > tracker Ch 12 -> SHOULD enqueue
        coEvery { catRepo.getCategoriesByMangaId(1L) } returns emptyList()
        coEvery { chRepo.getChapterByMangaId(1L) } returns listOf(
            Chapter.create().copy(id = 101L, mangaId = 1L, number = "15", read = true),
        )
        coEvery { trackRepo.getTracksByMangaId(1L) } returns listOf(
            Track(
                id = 11L,
                mangaId = 1L,
                trackerId = 2L,
                remoteId = 555L,
                libraryId = null,
                title = "Visible Manga",
                lastChapterRead = 12.0,
                totalChapters = 50L,
                status = 1L,
                score = 0.0,
                remoteUrl = "",
                startDate = null,
                finishDate = null,
                private = false,
            ),
        )

        // Manga 2: in locked vault category 99 -> MUST NOT enqueue while default profile is active
        coEvery { catRepo.getCategoriesByMangaId(2L) } returns listOf(
            Category(id = 99L, name = "Private", order = 1L, flags = 0L),
        )
        coEvery { chRepo.getChapterByMangaId(2L) } returns listOf(
            Chapter.create().copy(id = 201L, mangaId = 2L, number = "30", read = true),
        )
        coEvery { trackRepo.getTracksByMangaId(2L) } returns listOf(
            Track(
                id = 22L,
                mangaId = 2L,
                trackerId = 2L,
                remoteId = 777L,
                libraryId = null,
                title = "Vault Manga",
                lastChapterRead = 10.0,
                totalChapters = 50L,
                status = 1L,
                score = 0.0,
                remoteUrl = "",
                startDate = null,
                finishDate = null,
                private = false,
            ),
        )

        val bridge = CloudTrackerBridge(
            context = context,
            syncCoordinator = syncCoordinator,
            syncPreferences = syncPrefs,
            profileManager = profileManager,
            categoryRepository = catRepo,
            chapterRepository = chRepo,
            trackRepository = trackRepo,
            trackerManager = trackerManager,
            trackerSyncOutbox = outbox,
            scope = CoroutineScope(SupervisorJob()),
        )

        val queued = bridge.enqueueDeltaForProgressedManga(setOf(1L, 2L))
        assertEquals(1, queued)
        val pendingDefault = outbox.getPendingForProfile("default")
        assertEquals(1, pendingDefault.size)
        assertEquals(1L, pendingDefault.first().mangaId)
        assertEquals(15.0, pendingDefault.first().lastChapterRead)
        assertTrue(outbox.getPendingForProfile("vault-1").isEmpty())
    }

    @Test
    fun `buildAuditItem combines cloud state and tracker match into needsAttention accurately`() {
        val context = mockk<Context>(relaxed = true)
        val syncPrefs = SyncPreferences(InMemoryPreferenceStore())
        val trackerManager = mockk<TrackerManager>(relaxed = true)
        val aniList = mockk<BaseTracker>(relaxed = true)
        every { aniList.name } returns "AniList"
        every { aniList.isLoggedIn } returns true
        every { trackerManager.get(2L) } returns aniList

        val service = MangaSyncVerificationService(
            context = context,
            syncPreferences = syncPrefs,
            syncCoordinator = mockk(relaxed = true),
            profileManager = mockk(relaxed = true),
            mangaRepository = mockk(relaxed = true),
            categoryRepository = mockk(relaxed = true),
            chapterRepository = mockk(relaxed = true),
            trackRepository = mockk(relaxed = true),
            trackerManager = trackerManager,
            trackerSyncOutbox = TrackerSyncOutbox(InMemoryPreferenceStore(), json),
        )

        val manga = Manga.create().copy(id = 7L, source = 1L, url = "/m/7", title = "Dandadan")
        val chapters = listOf(Chapter.create().copy(id = 1L, mangaId = 7L, number = "50", read = true))
        val matchedTrack = Track(
            id = 1L,
            mangaId = 7L,
            trackerId = 2L,
            remoteId = 100L,
            libraryId = null,
            title = "Dandadan",
            lastChapterRead = 50.0,
            totalChapters = 100L,
            status = 1L,
            score = 0.0,
            remoteUrl = "",
            startDate = null,
            finishDate = null,
            private = false,
        )

        val okItem = service.buildAuditItem(
            manga = manga,
            chapters = chapters,
            tracks = listOf(matchedTrack),
            isCloudConnected = true,
            cloudSnapshot = MangaCloudSyncSnapshot(pendingOpCount = 0, lastSyncedAtMs = 9000L, hasEverSynced = true),
            pendingTrackerKeys = emptySet(),
        )
        assertTrue(okItem.isFullySynced)
        assertFalse(okItem.needsAttention)

        val behindItem = service.buildAuditItem(
            manga = manga,
            chapters = chapters,
            tracks = listOf(matchedTrack.copy(lastChapterRead = 45.0)),
            isCloudConnected = true,
            cloudSnapshot = MangaCloudSyncSnapshot(pendingOpCount = 1, lastSyncedAtMs = 9000L, hasEverSynced = true),
            pendingTrackerKeys = emptySet(),
        )
        assertTrue(behindItem.needsAttention)
        assertTrue(behindItem.hasCloudIssue)
        assertTrue(behindItem.hasTrackerBehind)
    }
}
