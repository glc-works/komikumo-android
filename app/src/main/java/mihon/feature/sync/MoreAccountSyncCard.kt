package mihon.feature.sync

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import mihon.feature.common.MihonHapticKind
import mihon.feature.common.rememberMihonHaptics
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Person
import mihon.icons.materialsymbols.rounded.Sync
import mihon.icons.materialsymbols.roundedfilled.Warning
import mihon.sync.model.SyncBackendType
import mihon.sync.model.SyncStatus
import mihon.i18n.fork.R as ForkR

@Composable
fun MoreAccountSyncCard(
    status: SyncStatus,
    onClickSignInGlc: () -> Unit,
    onClickSyncNow: () -> Unit,
    onClickOpenSyncSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onClickSignUpGlc: (() -> Unit)? = null,
) {
    val haptics = rememberMihonHaptics()
    val tone = MoreSyncCardFormatter.resolveTone(status)
    val isAlert = tone == MoreSyncCardTone.NEEDS_REAUTH || tone == MoreSyncCardTone.ERROR
    val cardColor = if (isAlert) {
        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }

    Surface(
        shape = mihon.feature.common.MsyncDesignTokens.CardShape,
        color = cardColor,
        tonalElevation = mihon.feature.common.MsyncDesignTokens.CardTonalElevation,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = mihon.feature.common.MsyncDesignTokens.ScreenHorizontalPadding, vertical = 6.dp),
    ) {
        if (!status.isConnected) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onClickOpenSyncSettings)
                    .padding(mihon.feature.common.MsyncDesignTokens.CardContentPadding),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Person,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(ForkR.string.more_sync_card_sign_in_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(ForkR.string.glc_ecosystem_benefit_caption),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = {
                            haptics(MihonHapticKind.ACTION_CONFIRM)
                            onClickSignInGlc()
                        },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Person,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(ForkR.string.more_sync_card_sign_in_action),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (onClickSignUpGlc != null) {
                        FilledTonalButton(
                            onClick = {
                                haptics(MihonHapticKind.ACTION_CONFIRM)
                                onClickSignUpGlc()
                            },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = stringResource(ForkR.string.glc_free_signup_short),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        TextButton(
                            onClick = onClickOpenSyncSettings,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Text(text = stringResource(ForkR.string.more_sync_card_other_backends))
                        }
                    }
                }
                if (onClickSignUpGlc != null) {
                    TextButton(
                        onClick = onClickOpenSyncSettings,
                        modifier = Modifier.align(Alignment.End),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text(text = stringResource(ForkR.string.more_sync_card_other_backends))
                    }
                }
            }
        } else {
            val accountTitle = MoreSyncCardFormatter.accountDisplayTitle(status)
            val relativeTimeLabel = formatRelativeSyncTime(
                MoreSyncCardFormatter.resolveRelativeTime(
                    lastSyncAtMs = status.lastSyncAtMs,
                    nowMs = System.currentTimeMillis(),
                ),
            )
            val subtitle = when (tone) {
                MoreSyncCardTone.SYNCING ->
                    status.progressMessage?.takeIf { it.isNotBlank() }
                        ?: stringResource(ForkR.string.more_sync_card_status_syncing)
                MoreSyncCardTone.NEEDS_REAUTH ->
                    stringResource(ForkR.string.more_sync_card_status_reauth)
                MoreSyncCardTone.ERROR ->
                    status.lastError?.takeIf { it.isNotBlank() }
                        ?: stringResource(ForkR.string.more_sync_card_status_ready)
                MoreSyncCardTone.PENDING ->
                    if (relativeTimeLabel != null) {
                        stringResource(
                            ForkR.string.more_sync_card_status_pending,
                            status.pendingOutboxCount,
                            relativeTimeLabel,
                        )
                    } else {
                        stringResource(ForkR.string.sync_pending_ops, status.pendingOutboxCount)
                    }
                MoreSyncCardTone.CONNECTED ->
                    if (relativeTimeLabel != null) {
                        stringResource(ForkR.string.more_sync_card_status_synced, relativeTimeLabel)
                    } else {
                        stringResource(ForkR.string.more_sync_card_status_ready)
                    }
                MoreSyncCardTone.DISCONNECTED -> ""
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onClickOpenSyncSettings)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val avatarBg = if (isAlert) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.primaryContainer
                }
                val avatarFg = if (isAlert) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onPrimaryContainer
                }
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(avatarBg),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        status.isSyncing -> {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = avatarFg,
                            )
                        }
                        isAlert -> {
                            Icon(
                                imageVector = MaterialSymbols.RoundedFilled.Warning,
                                contentDescription = null,
                                tint = avatarFg,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        else -> {
                            val initial = accountTitle.trim().firstOrNull()?.uppercaseChar()
                            if (initial != null) {
                                Text(
                                    text = initial.toString(),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = avatarFg,
                                )
                            } else {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.Sync,
                                    contentDescription = null,
                                    tint = avatarFg,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = accountTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isAlert) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = if (isAlert) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (tone == MoreSyncCardTone.NEEDS_REAUTH) {
                    FilledTonalButton(
                        enabled = !status.isSyncing,
                        onClick = {
                            haptics(MihonHapticKind.ACTION_CONFIRM)
                            if (status.backend == SyncBackendType.GLC_DRIVE) {
                                onClickSignInGlc()
                            } else {
                                onClickOpenSyncSettings()
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = stringResource(ForkR.string.more_sync_card_reauth_action),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                } else {
                    FilledTonalButton(
                        enabled = !status.isSyncing,
                        onClick = {
                            haptics(MihonHapticKind.ACTION_CONFIRM)
                            onClickSyncNow()
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Sync,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(ForkR.string.more_sync_card_sync_now),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun formatRelativeSyncTime(time: RelativeSyncTime): String? = when (time) {
    RelativeSyncTime.Never -> null
    RelativeSyncTime.JustNow -> stringResource(ForkR.string.more_sync_card_time_just_now)
    is RelativeSyncTime.Minutes -> stringResource(ForkR.string.more_sync_card_time_minutes, time.value)
    is RelativeSyncTime.Hours -> stringResource(ForkR.string.more_sync_card_time_hours, time.value)
    is RelativeSyncTime.Days -> stringResource(ForkR.string.more_sync_card_time_days, time.value)
}
