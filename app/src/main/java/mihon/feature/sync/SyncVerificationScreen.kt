package mihon.feature.sync

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import mihon.app.di.appGraph
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.CloudOff
import mihon.icons.materialsymbols.rounded.Refresh
import mihon.icons.materialsymbols.rounded.Sync
import mihon.icons.materialsymbols.roundedfilled.Warning
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.theme.active
import java.text.DateFormat
import java.util.Date
import kotlin.math.floor
import mihon.i18n.fork.R as ForkR

private enum class VerificationFilter {
    ALL,
    NEEDS_ATTENTION,
    CLOUD_PENDING,
    TRACKER_MISMATCH,
    SYNCED,
}

@Serializable
data object SyncVerificationScreen : NavKey {

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.current
        val scope = rememberCoroutineScope()
        val verificationService = remember { context.appGraph.mangaSyncVerificationService }
        val syncCoordinator = remember { context.appGraph.syncCoordinator }
        val syncStatus by syncCoordinator.status.collectAsState()

        var items by remember { mutableStateOf<List<MangaSyncAuditItem>>(emptyList()) }
        var isLoading by remember { mutableStateOf(true) }
        var isWorking by remember { mutableStateOf(false) }
        var verifyProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
        var selectedFilter by remember { mutableStateOf(VerificationFilter.ALL) }
        var refreshTrigger by remember { mutableIntStateOf(0) }

        LaunchedEffect(refreshTrigger, syncStatus.lastSyncAtMs, syncStatus.pendingOutboxCount) {
            isLoading = items.isEmpty()
            try {
                items = verificationService.auditActiveProfileLibrary()
            } finally {
                isLoading = false
            }
        }

        val attentionCount = remember(items) { items.count { it.needsAttention } }
        val cloudIssueCount = remember(items) { items.count { it.hasCloudIssue } }
        val trackerIssueCount = remember(items) { items.count { it.hasTrackerIssue } }
        val syncedCount = remember(items) { items.count { it.isFullySynced } }

        val filteredItems = remember(items, selectedFilter) {
            when (selectedFilter) {
                VerificationFilter.ALL -> items
                VerificationFilter.NEEDS_ATTENTION -> items.filter { it.needsAttention }
                VerificationFilter.CLOUD_PENDING -> items.filter { it.hasCloudIssue }
                VerificationFilter.TRACKER_MISMATCH -> items.filter { it.hasTrackerIssue }
                VerificationFilter.SYNCED -> items.filter { it.isFullySynced }
            }
        }

        val refreshTitle = stringResource(ForkR.string.sync_action_now)

        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(ForkR.string.sync_verification_title),
                    navigateUp = navigator::pop,
                    actions = {
                        AppBarActions(
                            listOf(
                                AppBar.Action(
                                    title = refreshTitle,
                                    icon = MaterialSymbols.Rounded.Refresh,
                                    onClick = { refreshTrigger++ },
                                ),
                            ),
                        )
                    },
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { contentPadding ->
            if (isLoading) {
                mihon.feature.common.ListRowSkeleton(contentPadding = contentPadding)
                return@Scaffold
            }

            LazyColumn(
                contentPadding = PaddingValues(
                    start = mihon.feature.common.MsyncDesignTokens.ScreenHorizontalPadding,
                    end = mihon.feature.common.MsyncDesignTokens.ScreenHorizontalPadding,
                    top = contentPadding.calculateTopPadding() + 8.dp,
                    bottom = contentPadding.calculateBottomPadding() + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(mihon.feature.common.MsyncDesignTokens.CardSpacing),
            ) {
                item(key = "summary_card") {
                    mihon.feature.common.MsyncHeroCard(
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = stringResource(ForkR.string.sync_verification_summary),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            verifyProgress?.let { (done, total) ->
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = stringResource(ForkR.string.sync_verify_checking_progress, done, total),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    LinearProgressIndicator(
                                        progress = { if (total > 0) done.toFloat() / total.toFloat() else 0f },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    modifier = Modifier.weight(1f),
                                    enabled = !isWorking && (cloudIssueCount > 0 || items.any { it.hasTrackerBehind }),
                                    onClick = {
                                        scope.launch {
                                            isWorking = true
                                            try {
                                                val pushedTrackers = verificationService.pushAllBehindTrackers(items)
                                                if (syncStatus.isConnected && cloudIssueCount > 0) {
                                                    val notSynced = items.filter {
                                                        it.cloudState == CloudMangaSyncState.NOT_SYNCED
                                                    }
                                                    if (notSynced.isNotEmpty()) {
                                                        syncCoordinator.forceReseedAndSync()
                                                    } else {
                                                        syncCoordinator.syncNow()
                                                    }
                                                }
                                                if (pushedTrackers > 0) {
                                                    Toast.makeText(
                                                        context,
                                                        context.getString(
                                                            ForkR.string.sync_verify_push_toast,
                                                            pushedTrackers,
                                                        ),
                                                        Toast.LENGTH_SHORT,
                                                    ).show()
                                                }
                                                refreshTrigger++
                                            } finally {
                                                isWorking = false
                                            }
                                        }
                                    },
                                ) {
                                    Icon(
                                        imageVector = MaterialSymbols.Rounded.Sync,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(ForkR.string.sync_verify_fix_all),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                OutlinedButton(
                                    modifier = Modifier.weight(1f),
                                    enabled = !isWorking && items.any { it.trackerItems.isNotEmpty() },
                                    onClick = {
                                        scope.launch {
                                            isWorking = true
                                            verifyProgress = 0 to items.sumOf { it.trackerItems.size }
                                            try {
                                                val res = verificationService.verifyRemoteTrackersThrottled(items) {
                                                        d,
                                                        t,
                                                    ->
                                                    verifyProgress = d to t
                                                }
                                                Toast.makeText(
                                                    context,
                                                    context.getString(
                                                        ForkR.string.sync_verify_remote_done_toast,
                                                        res.checkedCount,
                                                        res.failedCount,
                                                    ),
                                                    Toast.LENGTH_SHORT,
                                                ).show()
                                                refreshTrigger++
                                            } finally {
                                                verifyProgress = null
                                                isWorking = false
                                            }
                                        }
                                    },
                                ) {
                                    Text(
                                        text = stringResource(ForkR.string.sync_verify_check_remote),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "filter_chips") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = selectedFilter == VerificationFilter.ALL,
                            onClick = { selectedFilter = VerificationFilter.ALL },
                            label = { Text(stringResource(ForkR.string.sync_verify_filter_all, items.size)) },
                        )
                        FilterChip(
                            selected = selectedFilter == VerificationFilter.NEEDS_ATTENTION,
                            onClick = { selectedFilter = VerificationFilter.NEEDS_ATTENTION },
                            label = { Text(stringResource(ForkR.string.sync_verify_filter_attention, attentionCount)) },
                        )
                        FilterChip(
                            selected = selectedFilter == VerificationFilter.CLOUD_PENDING,
                            onClick = { selectedFilter = VerificationFilter.CLOUD_PENDING },
                            label = { Text(stringResource(ForkR.string.sync_verify_filter_cloud, cloudIssueCount)) },
                        )
                        FilterChip(
                            selected = selectedFilter == VerificationFilter.TRACKER_MISMATCH,
                            onClick = { selectedFilter = VerificationFilter.TRACKER_MISMATCH },
                            label = {
                                Text(stringResource(ForkR.string.sync_verify_filter_tracker, trackerIssueCount))
                            },
                        )
                        FilterChip(
                            selected = selectedFilter == VerificationFilter.SYNCED,
                            onClick = { selectedFilter = VerificationFilter.SYNCED },
                            label = { Text(stringResource(ForkR.string.sync_verify_filter_synced, syncedCount)) },
                        )
                    }
                }

                if (filteredItems.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            text = stringResource(ForkR.string.sync_verify_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 20.dp),
                        )
                    }
                } else {
                    items(items = filteredItems, key = { it.mangaId }) { item ->
                        MangaSyncAuditCard(
                            item = item,
                            enabled = !isWorking,
                            onOpenManga = { navigator.push(MangaRoute(item.mangaId)) },
                            onSyncCloud = {
                                scope.launch {
                                    isWorking = true
                                    try {
                                        verificationService.syncMangaToCloud(item.mangaId)
                                        refreshTrigger++
                                    } finally {
                                        isWorking = false
                                    }
                                }
                            },
                            onPushTrackers = {
                                scope.launch {
                                    isWorking = true
                                    try {
                                        val count = verificationService.pushBehindTrackersForManga(item.mangaId)
                                        if (count > 0) {
                                            Toast.makeText(
                                                context,
                                                context.getString(ForkR.string.sync_verify_push_toast, count),
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                        refreshTrigger++
                                    } finally {
                                        isWorking = false
                                    }
                                }
                            },
                            onPullTracker = { targetChapter ->
                                scope.launch {
                                    isWorking = true
                                    try {
                                        val marked = verificationService.pullFromTrackerToLocal(
                                            mangaId = item.mangaId,
                                            targetChapter = targetChapter,
                                        )
                                        Toast.makeText(
                                            context,
                                            context.getString(ForkR.string.sync_verify_pull_toast, marked),
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                        refreshTrigger++
                                    } finally {
                                        isWorking = false
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MangaSyncAuditCard(
    item: MangaSyncAuditItem,
    enabled: Boolean,
    onOpenManga: () -> Unit,
    onSyncCloud: () -> Unit,
    onPushTrackers: () -> Unit,
    onPullTracker: (Double) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onOpenManga),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (item.localMaxReadChapter > 0.0) {
                        stringResource(
                            ForkR.string.sync_verify_local_chapter,
                            formatChapterNumber(item.localMaxReadChapter),
                        )
                    } else {
                        stringResource(ForkR.string.sync_verify_local_unread)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                CloudStateBadge(item = item)
                if (item.trackerItems.isEmpty()) {
                    VerificationPill(
                        text = stringResource(ForkR.string.sync_verify_no_trackers),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    item.trackerItems.forEach { tr ->
                        TrackerStateBadge(tr = tr)
                    }
                }
            }

            if (item.hasCloudIssue || item.hasTrackerBehind || item.hasTrackerAhead) {
                val maxAheadChapter = item.trackerItems
                    .filter { it.state == TrackerMatchState.TRACKER_AHEAD }
                    .maxOfOrNull { it.remoteChapter }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    if (item.hasCloudIssue) {
                        FilledTonalButton(
                            enabled = enabled,
                            onClick = onSyncCloud,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = stringResource(ForkR.string.sync_verify_action_sync_cloud),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                    if (item.hasTrackerBehind) {
                        FilledTonalButton(
                            enabled = enabled,
                            onClick = onPushTrackers,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = stringResource(ForkR.string.sync_verify_action_push_tracker),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                    if (maxAheadChapter != null) {
                        OutlinedButton(
                            enabled = enabled,
                            onClick = { onPullTracker(maxAheadChapter) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    ForkR.string.sync_verify_action_pull_tracker,
                                    formatChapterNumber(maxAheadChapter),
                                ),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Provides a native [AppBar.Action] icon placed next to Download on [MangaToolbar] and hosts
 * the on-demand [MangaSyncVerificationDialog] when tapped.
 */
@Composable
fun rememberMangaSyncToolbarAction(
    mangaId: Long,
    chapterRevisionKey: Any?,
    trackingCount: Int,
): AppBar.Action? {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val verificationService = remember { context.appGraph.mangaSyncVerificationService }
    val syncStatus by context.appGraph.syncCoordinator.status.collectAsState()

    var auditItem by remember(mangaId) { mutableStateOf<MangaSyncAuditItem?>(null) }
    var showDialog by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(
        mangaId,
        chapterRevisionKey,
        trackingCount,
        syncStatus.backend,
        syncStatus.lastSyncAtMs,
        syncStatus.pendingOutboxCount,
        refreshTick,
    ) {
        if (syncStatus.isConnected || trackingCount > 0) {
            auditItem = verificationService.auditManga(mangaId)
        } else {
            auditItem = null
        }
    }

    val item = auditItem ?: return null
    if (item.cloudState == CloudMangaSyncState.OFFLINE && item.trackerItems.isEmpty()) return null

    if (showDialog) {
        MangaSyncVerificationDialog(
            item = item,
            onDismiss = { showDialog = false },
            onSyncCloud = {
                scope.launch {
                    verificationService.syncMangaToCloud(mangaId)
                    refreshTick++
                }
            },
            onPushTrackers = {
                scope.launch {
                    val count = verificationService.pushBehindTrackersForManga(mangaId)
                    if (count > 0) {
                        Toast.makeText(
                            context,
                            context.getString(ForkR.string.sync_verify_push_toast, count),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                    refreshTick++
                }
            },
            onPullTracker = { targetChapter ->
                scope.launch {
                    val marked = verificationService.pullFromTrackerToLocal(mangaId, targetChapter)
                    Toast.makeText(
                        context,
                        context.getString(ForkR.string.sync_verify_pull_toast, marked),
                        Toast.LENGTH_SHORT,
                    ).show()
                    refreshTick++
                }
            },
            onVerifyLive = {
                scope.launch {
                    val res = verificationService.verifyRemoteTrackersThrottled(listOf(item))
                    Toast.makeText(
                        context,
                        context.getString(
                            ForkR.string.sync_verify_remote_done_toast,
                            res.checkedCount,
                            res.failedCount,
                        ),
                        Toast.LENGTH_SHORT,
                    ).show()
                    refreshTick++
                }
            },
        )
    }

    val icon = when {
        item.cloudState == CloudMangaSyncState.NOT_SYNCED -> MaterialSymbols.Rounded.CloudOff
        item.hasTrackerBehind || item.hasTrackerAhead -> MaterialSymbols.RoundedFilled.Warning
        else -> MaterialSymbols.Rounded.Sync
    }
    val tint = when {
        item.cloudState == CloudMangaSyncState.NOT_SYNCED || item.hasTrackerBehind ->
            MaterialTheme.colorScheme.error
        item.cloudState == CloudMangaSyncState.PENDING_UPLOAD || item.hasTrackerPending || item.hasTrackerAhead ->
            MaterialTheme.colorScheme.active
        else -> LocalContentColor.current
    }

    return AppBar.Action(
        title = stringResource(ForkR.string.sync_verify_dialog_title),
        icon = icon,
        iconTint = tint,
        onClick = { showDialog = true },
    )
}

/**
 * Native Cloud Sync item rendered at the top of the Tracking sheet using the exact same
 * flat header + `surfaceContainerHighest` detail grid grammar as Mihon's `TrackInfoItem`.
 */
@Composable
fun CloudSyncTrackCard(
    mangaId: Long,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val verificationService = remember { context.appGraph.mangaSyncVerificationService }
    val syncStatus by context.appGraph.syncCoordinator.status.collectAsState()

    if (!syncStatus.isConnected) return

    var auditItem by remember(mangaId) { mutableStateOf<MangaSyncAuditItem?>(null) }
    var isWorking by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(
        mangaId,
        syncStatus.backend,
        syncStatus.lastSyncAtMs,
        syncStatus.pendingOutboxCount,
        refreshTick,
    ) {
        auditItem = verificationService.auditManga(mangaId)
    }

    val item = auditItem
    val maxAhead = item?.trackerItems
        ?.filter { it.state == TrackerMatchState.TRACKER_AHEAD }
        ?.maxOfOrNull { it.remoteChapter }

    val statusText = when (item?.cloudState) {
        CloudMangaSyncState.SYNCED -> stringResource(ForkR.string.sync_verify_cloud_ok)
        CloudMangaSyncState.PENDING_UPLOAD -> stringResource(
            ForkR.string.sync_verify_cloud_pending,
            item.pendingCloudOps,
        )
        CloudMangaSyncState.NOT_SYNCED -> stringResource(ForkR.string.sync_verify_cloud_not_synced)
        CloudMangaSyncState.OFFLINE -> stringResource(ForkR.string.sync_verify_cloud_offline)
        null -> "…"
    }
    val statusColor = when (item?.cloudState) {
        CloudMangaSyncState.SYNCED -> MaterialTheme.colorScheme.primary
        CloudMangaSyncState.NOT_SYNCED -> MaterialTheme.colorScheme.error
        CloudMangaSyncState.PENDING_UPLOAD -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val chapterText = when {
        item == null -> "—"
        item.localMaxReadChapter > 0.0 -> "Ch. ${formatChapterNumber(item.localMaxReadChapter)}"
        else -> stringResource(ForkR.string.sync_verify_device_not_started)
    }
    val chapterColor = when {
        item == null || item.localMaxReadChapter <= 0.0 -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.onSurface
    }
    val lastSyncText = item?.cloudLastSyncedAtMs?.let { ts ->
        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ts))
    } ?: "—"

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.Sync,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(24.dp),
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 16.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = stringResource(ForkR.string.pref_category_sync),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(ForkR.string.sync_verify_cloud_subtitle),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(
                enabled = !isWorking,
                onClick = {
                    scope.launch {
                        isWorking = true
                        try {
                            verificationService.syncMangaToCloud(mangaId)
                            refreshTick++
                        } finally {
                            isWorking = false
                        }
                    }
                },
            ) {
                if (isWorking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.Refresh,
                        contentDescription = stringResource(ForkR.string.sync_verify_action_sync_cloud),
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .padding(8.dp)
                .clip(RoundedCornerShape(6.dp)),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min),
                ) {
                    CloudTrackDetailCell(
                        label = stringResource(ForkR.string.sync_verify_label_cloud),
                        text = statusText,
                        color = statusColor,
                        modifier = Modifier.weight(1f),
                    )
                    VerticalDivider()
                    CloudTrackDetailCell(
                        label = stringResource(ForkR.string.sync_verify_label_device),
                        text = chapterText,
                        color = chapterColor,
                        modifier = Modifier.weight(1f),
                    )
                    VerticalDivider()
                    CloudTrackDetailCell(
                        label = stringResource(ForkR.string.sync_verify_label_last_sync),
                        text = lastSyncText,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }

                if (item != null && (item.hasTrackerBehind || maxAhead != null)) {
                    HorizontalDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min),
                    ) {
                        if (item.hasTrackerBehind) {
                            CloudTrackDetailCell(
                                text = stringResource(ForkR.string.sync_verify_action_push_tracker),
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Medium,
                                onClick = {
                                    if (!isWorking) {
                                        scope.launch {
                                            isWorking = true
                                            try {
                                                val result = verificationService.pushBehindTrackersLiveForManga(mangaId)
                                                val toastText = when {
                                                    result.failedTrackers.isNotEmpty() -> {
                                                        val (name, err) = result.failedTrackers.first()
                                                        context.getString(
                                                            ForkR.string.sync_verify_push_failed_toast,
                                                            name,
                                                            err,
                                                        )
                                                    }
                                                    result.cappedTrackers.isNotEmpty() -> {
                                                        context.getString(
                                                            ForkR.string.sync_verify_push_capped_toast,
                                                            result.cappedTrackers.joinToString(", "),
                                                        )
                                                    }
                                                    result.updatedCount > 0 -> {
                                                        context.getString(
                                                            ForkR.string.sync_verify_push_live_done_toast,
                                                            result.updatedCount,
                                                        )
                                                    }
                                                    else -> null
                                                }
                                                if (toastText != null) {
                                                    Toast.makeText(
                                                        context,
                                                        toastText,
                                                        Toast.LENGTH_LONG,
                                                    ).show()
                                                }
                                                refreshTick++
                                            } finally {
                                                isWorking = false
                                            }
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (item.hasTrackerBehind && maxAhead != null) {
                            VerticalDivider()
                        }
                        if (maxAhead != null) {
                            CloudTrackDetailCell(
                                text = stringResource(
                                    ForkR.string.sync_verify_action_pull_tracker,
                                    formatChapterNumber(maxAhead),
                                ),
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Medium,
                                onClick = {
                                    if (!isWorking) {
                                        scope.launch {
                                            isWorking = true
                                            try {
                                                val marked = verificationService.pullFromTrackerToLocal(
                                                    mangaId,
                                                    maxAhead,
                                                )
                                                Toast.makeText(
                                                    context,
                                                    context.getString(ForkR.string.sync_verify_pull_toast, marked),
                                                    Toast.LENGTH_SHORT,
                                                ).show()
                                                refreshTick++
                                            } finally {
                                                isWorking = false
                                            }
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CloudTrackDetailCell(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    label: String? = null,
    fontWeight: FontWeight? = null,
    onClick: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .fillMaxHeight()
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (label != null) {
            Text(
                text = label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(2.dp))
        }
        Text(
            text = text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = fontWeight,
            textAlign = TextAlign.Center,
            color = color,
        )
    }
}

@Composable
private fun MangaSyncVerificationDialog(
    item: MangaSyncAuditItem,
    onDismiss: () -> Unit,
    onSyncCloud: () -> Unit,
    onPushTrackers: () -> Unit,
    onPullTracker: (Double) -> Unit,
    onVerifyLive: () -> Unit,
) {
    val maxAhead = item.trackerItems
        .filter { it.state == TrackerMatchState.TRACKER_AHEAD }
        .maxOfOrNull { it.remoteChapter }
    val hasLoggedInTracker = item.trackerItems.any { it.state != TrackerMatchState.NOT_LOGGED_IN }

    val deviceProgressText = if (item.localMaxReadChapter > 0.0) {
        "Ch. ${formatChapterNumber(item.localMaxReadChapter)}"
    } else {
        stringResource(ForkR.string.sync_verify_device_not_started)
    }
    val cloudStatusBase = when (item.cloudState) {
        CloudMangaSyncState.SYNCED -> stringResource(ForkR.string.sync_verify_cloud_ok)
        CloudMangaSyncState.PENDING_UPLOAD -> stringResource(
            ForkR.string.sync_verify_cloud_pending,
            item.pendingCloudOps,
        )
        CloudMangaSyncState.NOT_SYNCED -> stringResource(ForkR.string.sync_verify_cloud_not_synced)
        CloudMangaSyncState.OFFLINE -> stringResource(ForkR.string.sync_verify_cloud_offline)
    }
    val cloudTimeText = item.cloudLastSyncedAtMs?.let { ts ->
        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ts))
    }
    val cloudStatusText = if (cloudTimeText != null && item.cloudState == CloudMangaSyncState.SYNCED) {
        "$cloudStatusBase · $cloudTimeText"
    } else {
        cloudStatusBase
    }
    val cloudStatusColor = when (item.cloudState) {
        CloudMangaSyncState.SYNCED -> MaterialTheme.colorScheme.primary
        CloudMangaSyncState.NOT_SYNCED -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val primaryIsPull = maxAhead != null
    val primaryIsPush = !primaryIsPull && item.hasTrackerBehind
    val primaryIsCloud = !primaryIsPull && !primaryIsPush && item.cloudState != CloudMangaSyncState.OFFLINE

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(ForkR.string.sync_verify_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SyncStatusKeyValueRow(
                            label = stringResource(ForkR.string.sync_verify_label_device),
                            value = deviceProgressText,
                            valueColor = MaterialTheme.colorScheme.onSurface,
                        )
                        if (item.cloudState != CloudMangaSyncState.OFFLINE) {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                            )
                            SyncStatusKeyValueRow(
                                label = stringResource(ForkR.string.pref_category_sync),
                                value = cloudStatusText,
                                valueColor = cloudStatusColor,
                            )
                        }
                    }
                }

                if (item.trackerItems.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(ForkR.string.sync_verify_trackers_section),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 2.dp),
                        )
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                item.trackerItems.forEachIndexed { index, tr ->
                                    if (index > 0) {
                                        HorizontalDivider(
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                        )
                                    }
                                    val chText = formatChapterNumber(tr.remoteChapter)
                                    val (trValue, trColor) = when (tr.state) {
                                        TrackerMatchState.MATCHED ->
                                            stringResource(ForkR.string.sync_verify_tracker_status_matched, chText) to
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                        TrackerMatchState.TRACKER_AHEAD ->
                                            stringResource(ForkR.string.sync_verify_tracker_status_ahead, chText) to
                                                MaterialTheme.colorScheme.primary
                                        TrackerMatchState.TRACKER_BEHIND ->
                                            stringResource(ForkR.string.sync_verify_tracker_status_behind, chText) to
                                                MaterialTheme.colorScheme.error
                                        TrackerMatchState.PENDING_RETRY ->
                                            stringResource(ForkR.string.sync_verify_tracker_status_pending, chText) to
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                        TrackerMatchState.NOT_LOGGED_IN ->
                                            stringResource(ForkR.string.sync_verify_tracker_status_logged_out) to
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                    SyncStatusKeyValueRow(
                                        label = tr.trackerName,
                                        value = trValue,
                                        valueColor = trColor,
                                    )
                                }
                            }
                        }
                        if (maxAhead != null) {
                            Text(
                                text = stringResource(ForkR.string.sync_verify_hint_ahead),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 2.dp),
                            )
                        } else if (item.hasTrackerBehind) {
                            Text(
                                text = stringResource(ForkR.string.sync_verify_hint_behind),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 2.dp),
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (primaryIsPull && maxAhead != null) {
                        Button(
                            onClick = { onPullTracker(maxAhead) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = stringResource(
                                    ForkR.string.sync_verify_action_pull_tracker,
                                    formatChapterNumber(maxAhead),
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else if (primaryIsPush) {
                        Button(
                            onClick = onPushTrackers,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(ForkR.string.sync_verify_action_push_tracker))
                        }
                    } else if (primaryIsCloud) {
                        Button(
                            onClick = onSyncCloud,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(ForkR.string.sync_verify_action_sync_cloud))
                        }
                    }

                    if (primaryIsPull && item.hasTrackerBehind) {
                        FilledTonalButton(
                            onClick = onPushTrackers,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(ForkR.string.sync_verify_action_push_tracker))
                        }
                    }

                    val showSecondaryCloud = !primaryIsCloud && item.cloudState != CloudMangaSyncState.OFFLINE
                    if (showSecondaryCloud || hasLoggedInTracker) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (showSecondaryCloud) {
                                OutlinedButton(
                                    onClick = onSyncCloud,
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                ) {
                                    Text(
                                        text = stringResource(ForkR.string.sync_verify_action_sync_cloud),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (hasLoggedInTracker) {
                                OutlinedButton(
                                    onClick = onVerifyLive,
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                ) {
                                    Text(
                                        text = stringResource(ForkR.string.sync_verify_action_check_live),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(ForkR.string.sync_verify_close))
            }
        },
    )
}

@Composable
private fun SyncStatusKeyValueRow(
    label: String,
    value: String,
    valueColor: Color,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CloudStateBadge(item: MangaSyncAuditItem) {
    when (item.cloudState) {
        CloudMangaSyncState.SYNCED -> VerificationPill(
            text = stringResource(ForkR.string.sync_verify_cloud_ok),
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        )
        CloudMangaSyncState.PENDING_UPLOAD -> VerificationPill(
            text = stringResource(ForkR.string.sync_verify_cloud_pending, item.pendingCloudOps),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.primary,
        )
        CloudMangaSyncState.NOT_SYNCED -> VerificationPill(
            text = stringResource(ForkR.string.sync_verify_cloud_not_synced),
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        )
        CloudMangaSyncState.OFFLINE -> VerificationPill(
            text = stringResource(ForkR.string.sync_verify_cloud_offline),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun TrackerStateBadge(tr: TrackerVerificationItem) {
    val chText = formatChapterNumber(tr.remoteChapter)
    when (tr.state) {
        TrackerMatchState.MATCHED -> VerificationPill(
            text = stringResource(ForkR.string.sync_verify_tracker_matched, tr.trackerName, chText),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TrackerMatchState.TRACKER_BEHIND -> VerificationPill(
            text = stringResource(ForkR.string.sync_verify_tracker_behind, tr.trackerName, chText),
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        )
        TrackerMatchState.TRACKER_AHEAD -> VerificationPill(
            text = stringResource(ForkR.string.sync_verify_tracker_ahead, tr.trackerName, chText),
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        )
        TrackerMatchState.PENDING_RETRY -> VerificationPill(
            text = stringResource(ForkR.string.sync_verify_tracker_pending, tr.trackerName, chText),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TrackerMatchState.NOT_LOGGED_IN -> VerificationPill(
            text = stringResource(ForkR.string.sync_verify_tracker_logged_out, tr.trackerName),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun VerificationPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = containerColor,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
        )
    }
}

private fun formatChapterNumber(value: Double): String {
    return if (floor(value) == value) {
        value.toLong().toString()
    } else {
        value.toString()
    }
}
