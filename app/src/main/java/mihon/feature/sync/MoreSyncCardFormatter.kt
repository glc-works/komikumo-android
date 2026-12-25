package mihon.feature.sync

import mihon.sync.auth.GlcMailboxOption
import mihon.sync.model.SyncBackendType
import mihon.sync.model.SyncStatus

enum class MoreSyncCardTone {
    DISCONNECTED,
    SYNCING,
    CONNECTED,
    PENDING,
    NEEDS_REAUTH,
    ERROR,
}

sealed interface RelativeSyncTime {
    data object Never : RelativeSyncTime
    data object JustNow : RelativeSyncTime
    data class Minutes(val value: Int) : RelativeSyncTime
    data class Hours(val value: Int) : RelativeSyncTime
    data class Days(val value: Int) : RelativeSyncTime
}

object MoreSyncCardFormatter {

    fun resolveTone(status: SyncStatus): MoreSyncCardTone = when {
        !status.isConnected -> MoreSyncCardTone.DISCONNECTED
        status.isSyncing -> MoreSyncCardTone.SYNCING
        status.requiresReauth -> MoreSyncCardTone.NEEDS_REAUTH
        status.lastError != null -> MoreSyncCardTone.ERROR
        status.pendingOutboxCount > 0 -> MoreSyncCardTone.PENDING
        else -> MoreSyncCardTone.CONNECTED
    }

    fun resolveRelativeTime(lastSyncAtMs: Long, nowMs: Long): RelativeSyncTime {
        if (lastSyncAtMs <= 0L) return RelativeSyncTime.Never
        val elapsedSec = ((nowMs - lastSyncAtMs) / 1_000L).coerceAtLeast(0L)
        return when {
            elapsedSec < 60L -> RelativeSyncTime.JustNow
            elapsedSec < 3_600L -> RelativeSyncTime.Minutes((elapsedSec / 60L).toInt())
            elapsedSec < 86_400L -> RelativeSyncTime.Hours((elapsedSec / 3_600L).toInt())
            else -> RelativeSyncTime.Days((elapsedSec / 86_400L).toInt())
        }
    }

    fun accountDisplayTitle(status: SyncStatus): String {
        val trimmed = status.accountLabel.trim()
        if (trimmed.isNotEmpty()) return trimmed
        return when (status.backend) {
            SyncBackendType.GLC_DRIVE -> "GL Account"
            SyncBackendType.CUSTOM_WEBDAV -> "WebDAV"
            SyncBackendType.CUSTOM_S3 -> "S3"
            SyncBackendType.NONE -> ""
        }
    }

    fun orderMailboxesForPicker(mailboxes: List<GlcMailboxOption>): List<GlcMailboxOption> {
        return mailboxes.sortedWith(
            compareByDescending<GlcMailboxOption> { it.isPrimary }
                .thenBy { it.address.lowercase() },
        )
    }
}
