package mihon.feature.sync

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import mihon.sync.auth.GlcMailboxOption
import mihon.sync.model.SyncBackendType
import mihon.sync.model.SyncStatus
import org.junit.jupiter.api.Test

class WaveCSyncAccountTest {

    @Test
    fun `resolveTone classifies disconnected, syncing, reauth, error, pending, and connected states`() {
        MoreSyncCardFormatter.resolveTone(SyncStatus(backend = SyncBackendType.NONE)) shouldBe
            MoreSyncCardTone.DISCONNECTED

        MoreSyncCardFormatter.resolveTone(
            SyncStatus(backend = SyncBackendType.GLC_DRIVE, isSyncing = true),
        ) shouldBe MoreSyncCardTone.SYNCING

        MoreSyncCardFormatter.resolveTone(
            SyncStatus(backend = SyncBackendType.GLC_DRIVE, requiresReauth = true),
        ) shouldBe MoreSyncCardTone.NEEDS_REAUTH

        MoreSyncCardFormatter.resolveTone(
            SyncStatus(backend = SyncBackendType.GLC_DRIVE, lastError = "Network timeout"),
        ) shouldBe MoreSyncCardTone.ERROR

        MoreSyncCardFormatter.resolveTone(
            SyncStatus(backend = SyncBackendType.GLC_DRIVE, pendingOutboxCount = 4),
        ) shouldBe MoreSyncCardTone.PENDING

        MoreSyncCardFormatter.resolveTone(
            SyncStatus(backend = SyncBackendType.GLC_DRIVE, accountLabel = "user@glcode.id"),
        ) shouldBe MoreSyncCardTone.CONNECTED
    }

    @Test
    fun `resolveRelativeTime formats never, just now, minutes, hours, and days`() {
        val now = 1_700_000_000_000L
        MoreSyncCardFormatter.resolveRelativeTime(0L, now) shouldBe RelativeSyncTime.Never
        MoreSyncCardFormatter.resolveRelativeTime(now - 25_000L, now) shouldBe RelativeSyncTime.JustNow
        MoreSyncCardFormatter.resolveRelativeTime(now - 5 * 60_000L, now) shouldBe RelativeSyncTime.Minutes(5)
        MoreSyncCardFormatter.resolveRelativeTime(now - 3 * 3_600_000L, now) shouldBe RelativeSyncTime.Hours(3)
        MoreSyncCardFormatter.resolveRelativeTime(now - 2 * 86_400_000L, now) shouldBe RelativeSyncTime.Days(2)
    }

    @Test
    fun `accountDisplayTitle prefers accountLabel and falls back cleanly by backend`() {
        MoreSyncCardFormatter.accountDisplayTitle(
            SyncStatus(backend = SyncBackendType.GLC_DRIVE, accountLabel = "  alice@glcode.id  "),
        ) shouldBe "alice@glcode.id"

        MoreSyncCardFormatter.accountDisplayTitle(
            SyncStatus(backend = SyncBackendType.GLC_DRIVE, accountLabel = ""),
        ) shouldBe "GL Account"

        MoreSyncCardFormatter.accountDisplayTitle(
            SyncStatus(backend = SyncBackendType.CUSTOM_WEBDAV, accountLabel = ""),
        ) shouldBe "WebDAV"
    }

    @Test
    fun `orderMailboxesForPicker places primary mailbox first then alphabetical`() {
        val options = listOf(
            GlcMailboxOption(address = "zebra@glcode.id", isPrimary = false),
            GlcMailboxOption(address = "alpha@glcode.id", isPrimary = false),
            GlcMailboxOption(address = "main@glcode.id", isPrimary = true),
        )
        MoreSyncCardFormatter.orderMailboxesForPicker(options).map { it.address } shouldContainExactly
            listOf("main@glcode.id", "alpha@glcode.id", "zebra@glcode.id")
    }
}
