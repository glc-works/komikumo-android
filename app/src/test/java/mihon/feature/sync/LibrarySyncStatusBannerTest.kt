package mihon.feature.sync

import mihon.sync.model.SyncBackendType
import mihon.sync.model.SyncStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class LibrarySyncStatusBannerTest {

    @Test
    fun `returns null when disconnected or actively syncing or healthy`() {
        assertNull(
            computeLibrarySyncBannerState(
                status = SyncStatus(backend = SyncBackendType.NONE, requiresReauth = true),
                isOnline = true,
                wifiPaused = false,
            ),
        )
        assertNull(
            computeLibrarySyncBannerState(
                status = SyncStatus(backend = SyncBackendType.GLC_DRIVE, isSyncing = true, lastError = "boom"),
                isOnline = true,
                wifiPaused = false,
            ),
        )
        assertNull(
            computeLibrarySyncBannerState(
                status = SyncStatus(backend = SyncBackendType.GLC_DRIVE, pendingOutboxCount = 0),
                isOnline = true,
                wifiPaused = false,
            ),
        )
    }

    @Test
    fun `prioritizes reauth over offline wifi and generic errors`() {
        val banner = computeLibrarySyncBannerState(
            status = SyncStatus(
                backend = SyncBackendType.GLC_DRIVE,
                requiresReauth = true,
                pendingOutboxCount = 5,
                lastError = "401",
            ),
            isOnline = false,
            wifiPaused = true,
        )
        assertEquals(LibrarySyncBannerKind.REAUTH, banner?.kind)
    }

    @Test
    fun `surfaces offline pending and wifi paused only when outbox has changes`() {
        assertNull(
            computeLibrarySyncBannerState(
                status = SyncStatus(backend = SyncBackendType.GLC_DRIVE, pendingOutboxCount = 0),
                isOnline = false,
                wifiPaused = false,
            ),
        )
        val offline = computeLibrarySyncBannerState(
            status = SyncStatus(backend = SyncBackendType.GLC_DRIVE, pendingOutboxCount = 3),
            isOnline = false,
            wifiPaused = false,
        )
        assertEquals(LibrarySyncBannerKind.OFFLINE_PENDING, offline?.kind)
        assertEquals(3, offline?.pendingCount)

        val wifi = computeLibrarySyncBannerState(
            status = SyncStatus(backend = SyncBackendType.GLC_DRIVE, pendingOutboxCount = 2),
            isOnline = true,
            wifiPaused = true,
        )
        assertEquals(LibrarySyncBannerKind.WIFI_PAUSED, wifi?.kind)
        assertEquals(2, wifi?.pendingCount)
    }

    @Test
    fun `surfaces generic sync error truncated to 120 chars`() {
        val longError = "E".repeat(200)
        val banner = computeLibrarySyncBannerState(
            status = SyncStatus(backend = SyncBackendType.GLC_DRIVE, lastError = longError),
            isOnline = true,
            wifiPaused = false,
        )
        assertEquals(LibrarySyncBannerKind.ERROR, banner?.kind)
        assertEquals(120, banner?.detail?.length)
    }
}
