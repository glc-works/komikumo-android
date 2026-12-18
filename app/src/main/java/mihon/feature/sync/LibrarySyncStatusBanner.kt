package mihon.feature.sync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import mihon.feature.common.MsyncDesignTokens
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.CloudOff
import mihon.icons.materialsymbols.rounded.Error
import mihon.icons.materialsymbols.rounded.Sync
import mihon.sync.model.SyncStatus
import mihon.i18n.fork.R as ForkR

enum class LibrarySyncBannerKind {
    REAUTH,
    OFFLINE_PENDING,
    WIFI_PAUSED,
    ERROR,
}

data class LibrarySyncBannerState(
    val kind: LibrarySyncBannerKind,
    val detail: String? = null,
    val pendingCount: Int = 0,
)

/**
 * Pure selector for the non-intrusive Library sync banner.
 * Returns `null` when sync is healthy, actively running, or disconnected.
 */
fun computeLibrarySyncBannerState(
    status: SyncStatus,
    isOnline: Boolean,
    wifiPaused: Boolean,
): LibrarySyncBannerState? {
    if (!status.isConnected || status.isSyncing) return null
    if (status.requiresReauth) {
        return LibrarySyncBannerState(kind = LibrarySyncBannerKind.REAUTH)
    }
    if (!isOnline && status.pendingOutboxCount > 0) {
        return LibrarySyncBannerState(
            kind = LibrarySyncBannerKind.OFFLINE_PENDING,
            pendingCount = status.pendingOutboxCount,
        )
    }
    if (wifiPaused && status.pendingOutboxCount > 0) {
        return LibrarySyncBannerState(
            kind = LibrarySyncBannerKind.WIFI_PAUSED,
            pendingCount = status.pendingOutboxCount,
        )
    }
    val err = status.lastError?.trim().orEmpty()
    if (err.isNotEmpty()) {
        return LibrarySyncBannerState(
            kind = LibrarySyncBannerKind.ERROR,
            detail = err.take(120),
        )
    }
    return null
}

@Composable
fun LibrarySyncStatusBanner(
    banner: LibrarySyncBannerState,
    onAction: () -> Unit,
    onDismiss: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val isErrorTone = banner.kind == LibrarySyncBannerKind.REAUTH || banner.kind == LibrarySyncBannerKind.ERROR
    val containerColor = if (isErrorTone) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = if (isErrorTone) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }
    val icon = when (banner.kind) {
        LibrarySyncBannerKind.REAUTH, LibrarySyncBannerKind.ERROR -> MaterialSymbols.Rounded.Error
        LibrarySyncBannerKind.OFFLINE_PENDING -> MaterialSymbols.Rounded.CloudOff
        LibrarySyncBannerKind.WIFI_PAUSED -> MaterialSymbols.Rounded.Sync
    }
    val title = when (banner.kind) {
        LibrarySyncBannerKind.REAUTH -> stringResource(ForkR.string.library_sync_banner_reauth_title)
        LibrarySyncBannerKind.OFFLINE_PENDING -> stringResource(
            ForkR.string.library_sync_banner_offline_title,
            banner.pendingCount,
        )
        LibrarySyncBannerKind.WIFI_PAUSED -> stringResource(ForkR.string.library_sync_banner_wifi_title)
        LibrarySyncBannerKind.ERROR -> stringResource(ForkR.string.library_sync_banner_error_title)
    }
    val subtitle = when (banner.kind) {
        LibrarySyncBannerKind.REAUTH -> stringResource(ForkR.string.library_sync_banner_reauth_subtitle)
        LibrarySyncBannerKind.OFFLINE_PENDING -> stringResource(ForkR.string.library_sync_banner_offline_subtitle)
        LibrarySyncBannerKind.WIFI_PAUSED -> stringResource(ForkR.string.library_sync_banner_wifi_subtitle)
        LibrarySyncBannerKind.ERROR ->
            banner.detail
                ?: stringResource(ForkR.string.library_sync_banner_error_subtitle)
    }
    val actionLabel = when (banner.kind) {
        LibrarySyncBannerKind.REAUTH -> stringResource(ForkR.string.more_sync_card_reauth_action)
        LibrarySyncBannerKind.OFFLINE_PENDING -> stringResource(ForkR.string.library_sync_banner_info_action)
        LibrarySyncBannerKind.WIFI_PAUSED -> stringResource(ForkR.string.sync_action_now)
        LibrarySyncBannerKind.ERROR -> stringResource(ForkR.string.library_sync_banner_retry_action)
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = MsyncDesignTokens.CardShape,
        color = containerColor,
        contentColor = contentColor,
        tonalElevation = MsyncDesignTokens.CardTonalElevation,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor.copy(alpha = 0.86f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            FilledTonalButton(onClick = onAction) {
                Text(
                    text = actionLabel,
                    maxLines = 1,
                )
            }
            if (onDismiss != null && banner.kind != LibrarySyncBannerKind.REAUTH) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.Close,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}
