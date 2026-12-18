package eu.kanade.presentation.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AdaptiveSheet
import eu.kanade.presentation.manga.components.CommunityAuthPromptCard
import eu.kanade.presentation.manga.components.CommunityCommentCard
import eu.kanade.presentation.manga.components.CommunityOptInCard
import eu.kanade.presentation.manga.components.formatChapterNumber
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import mihon.feature.social.CloudComment
import mihon.feature.social.CloudCommentSort
import mihon.feature.social.CloudWorkSummary
import mihon.feature.sync.GlcSyncAuthLauncher
import mihon.sync.model.CanonicalMetadataMapper
import tachiyomi.domain.manga.model.Manga
import androidx.compose.ui.res.stringResource as androidStringResource
import mihon.i18n.fork.R as ForkR
import tachiyomi.presentation.core.util.collectAsState as collectPrefAsState

/**
 * In-reader chapter comments sheet backed by `glc-works/msync-cloud`.
 * Auto-scoped to the currently open chapter number, with Top/New sorting, spoiler tap-to-reveal,
 * 1-tap upvotes, own-comment delete, reporting, and 1-tap GLC ID sign-up/sign-in.
 * Strictly blocked on Private Vault (NSFW) profiles.
 */
@Composable
fun ReaderChapterCommentsSheet(
    manga: Manga,
    chapterNumber: Double?,
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    val profileState by context.appGraph.profileManager.state.collectAsState()
    if (!mihon.feature.social.CatalogContributionMapper.isPublicIndexableManga(manga, profileState.activeProfile)) {
        LaunchedEffect(Unit) { onDismissRequest() }
        return
    }

    val enabled by context.appGraph.syncPreferences.communityCatalogEnabled.collectPrefAsState()
    val client = remember { context.appGraph.msyncCloudClient }
    val scope = rememberCoroutineScope()

    val validChapter = chapterNumber?.takeIf { it >= 0.0 }
    var summary by remember(manga.id) { mutableStateOf<CloudWorkSummary?>(null) }
    var comments by remember(manga.id, validChapter) { mutableStateOf<List<CloudComment>>(emptyList()) }
    var sortMode by remember(manga.id, validChapter) { mutableStateOf(CloudCommentSort.TOP) }
    var isLoading by remember(manga.id, validChapter, enabled) { mutableStateOf(false) }
    var revealedSpoilers by remember(manga.id, validChapter) { mutableStateOf(emptySet<String>()) }
    var reportedIds by remember(manga.id, validChapter) { mutableStateOf(emptySet<String>()) }
    var commentDraft by remember(manga.id, validChapter) { mutableStateOf("") }
    var markSpoiler by remember(manga.id, validChapter) { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }

    LaunchedEffect(manga.id, manga.title, enabled) {
        if (!enabled) return@LaunchedEffect
        isLoading = true
        try {
            val fingerprint = CanonicalMetadataMapper.buildFingerprint(manga) ?: return@LaunchedEffect
            summary = client.resolveWork(
                title = manga.title,
                author = manga.author,
                fingerprint = fingerprint,
            )
        } finally {
            isLoading = false
        }
    }

    LaunchedEffect(summary?.workId, validChapter, sortMode, enabled) {
        val workId = summary?.workId ?: return@LaunchedEffect
        if (!enabled) return@LaunchedEffect
        isLoading = true
        try {
            comments = client.fetchComments(
                workId = workId,
                chapterNumber = validChapter,
                sort = sortMode,
            )
        } finally {
            isLoading = false
        }
    }

    val headerTitle = if (validChapter != null) {
        androidStringResource(ForkR.string.community_reader_chapter_header, formatChapterNumber(validChapter))
    } else {
        androidStringResource(ForkR.string.community_reader_comments_title)
    }

    AdaptiveSheet(onDismissRequest = onDismissRequest) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = headerTitle,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )

            if (!enabled) {
                CommunityOptInCard(
                    onEnable = { context.appGraph.syncPreferences.communityCatalogEnabled.set(true) },
                )
                return@Column
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = sortMode == CloudCommentSort.TOP,
                    onClick = { sortMode = CloudCommentSort.TOP },
                    label = { Text(androidStringResource(ForkR.string.community_sort_top)) },
                )
                FilterChip(
                    selected = sortMode == CloudCommentSort.NEW,
                    onClick = { sortMode = CloudCommentSort.NEW },
                    label = { Text(androidStringResource(ForkR.string.community_sort_new)) },
                )
            }

            HorizontalDivider()

            val currentWorkId = summary?.workId
            val hasAuth = client.hasAuthToken()

            if (isLoading && comments.isEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 20.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    CircularProgressIndicator()
                }
            } else if (comments.isEmpty()) {
                Text(
                    text = androidStringResource(ForkR.string.community_empty_comments),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(comments, key = { it.id }) { comment ->
                        CommunityCommentCard(
                            comment = comment,
                            isRevealed = comment.id in revealedSpoilers,
                            isReported = comment.id in reportedIds,
                            canInteract = hasAuth && currentWorkId != null,
                            onRevealSpoiler = { revealedSpoilers = revealedSpoilers + comment.id },
                            onToggleVote = {
                                val workId = currentWorkId ?: return@CommunityCommentCard
                                scope.launch {
                                    val res = client.toggleCommentVote(workId, comment.id) ?: return@launch
                                    comments = comments.map { existing ->
                                        if (existing.id == comment.id) {
                                            existing.copy(likeCount = res.likeCount, viewerLiked = res.liked)
                                        } else {
                                            existing
                                        }
                                    }
                                }
                            },
                            onDelete = {
                                val workId = currentWorkId ?: return@CommunityCommentCard
                                scope.launch {
                                    if (client.deleteComment(workId, comment.id)) {
                                        comments = comments.filterNot { it.id == comment.id }
                                    }
                                }
                            },
                            onReport = {
                                val workId = currentWorkId ?: return@CommunityCommentCard
                                scope.launch {
                                    val res = client.reportComment(workId, comment.id) ?: return@launch
                                    reportedIds = reportedIds + comment.id
                                    if (res.hidden) {
                                        comments = comments.filterNot { it.id == comment.id }
                                    }
                                }
                            },
                        )
                    }
                }
            }

            HorizontalDivider()

            if (hasAuth) {
                if (currentWorkId != null) {
                    OutlinedTextField(
                        value = commentDraft,
                        onValueChange = { commentDraft = it },
                        placeholder = { Text(androidStringResource(ForkR.string.community_reader_comment_hint)) },
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        FilterChip(
                            selected = markSpoiler,
                            onClick = { markSpoiler = !markSpoiler },
                            label = { Text(androidStringResource(ForkR.string.community_mark_spoiler)) },
                        )
                        TextButton(
                            enabled = !isSubmitting && commentDraft.isNotBlank(),
                            onClick = {
                                val draft = commentDraft
                                val spoiler = markSpoiler
                                scope.launch {
                                    isSubmitting = true
                                    try {
                                        val posted = client.postComment(
                                            workId = currentWorkId,
                                            body = draft,
                                            chapterNumber = validChapter,
                                            isSpoiler = spoiler,
                                        )
                                        if (posted != null) {
                                            comments = listOf(posted) + comments
                                            commentDraft = ""
                                            markSpoiler = false
                                        }
                                    } finally {
                                        isSubmitting = false
                                    }
                                }
                            },
                        ) {
                            Text(androidStringResource(ForkR.string.community_post_action))
                        }
                    }
                }
            } else {
                CommunityAuthPromptCard(
                    onSignIn = { GlcSyncAuthLauncher.startSignIn(context, context.appGraph.syncCoordinator) },
                    onSignUp = { GlcSyncAuthLauncher.startSignUp(context, context.appGraph.syncCoordinator) },
                )
            }
        }
    }
}
