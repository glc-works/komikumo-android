package eu.kanade.presentation.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AdaptiveSheet
import eu.kanade.presentation.manga.components.CommunityAuthPromptCard
import eu.kanade.presentation.manga.components.CommunityCommentCard
import eu.kanade.presentation.manga.components.CommunityCommentComposer
import eu.kanade.presentation.manga.components.CommunityOptInCard
import eu.kanade.presentation.manga.components.CommunitySortFilterBar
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
 * In-reader X-style chapter comments sheet backed by `glc-works/komikumo-cloud`.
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
    val syncStatus by context.appGraph.syncCoordinator.status.collectAsState()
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
            ).distinctBy { it.id }
        } finally {
            isLoading = false
        }
    }

    val headerTitle = if (validChapter != null) {
        androidStringResource(ForkR.string.community_reader_chapter_header, formatChapterNumber(validChapter))
    } else {
        androidStringResource(ForkR.string.community_reader_comments_title)
    }

    val scheme = MaterialTheme.colorScheme
    val viewerHandle = syncStatus.accountLabel.ifBlank { "U" }

    AdaptiveSheet(onDismissRequest = onDismissRequest) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 14.dp, bottom = 10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = headerTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (comments.isNotEmpty()) {
                    Surface(
                        shape = CircleShape,
                        color = scheme.surfaceContainerHigh,
                        contentColor = scheme.onSurfaceVariant,
                    ) {
                        Text(
                            text = comments.size.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                }
            }

            if (!enabled) {
                Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    CommunityOptInCard(
                        onEnable = { context.appGraph.syncPreferences.communityCatalogEnabled.set(true) },
                    )
                }
                return@Column
            }

            CommunitySortFilterBar(
                sortMode = sortMode,
                onSortChange = { sortMode = it },
            )

            val currentWorkId = summary?.workId
            val hasAuth = client.hasAuthToken()

            if (isLoading && comments.isEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    CircularProgressIndicator()
                }
            } else if (comments.isEmpty()) {
                Text(
                    text = androidStringResource(ForkR.string.community_empty_comments),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 28.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 340.dp),
                ) {
                    itemsIndexed(comments, key = { _, item -> item.id }) { index, comment ->
                        CommunityCommentCard(
                            comment = comment,
                            isRevealed = comment.id in revealedSpoilers,
                            isReported = comment.id in reportedIds,
                            canInteract = hasAuth && currentWorkId != null,
                            showDivider = index < comments.lastIndex,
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

            HorizontalDivider(
                thickness = 0.5.dp,
                color = scheme.outlineVariant.copy(alpha = 0.6f),
            )

            if (hasAuth) {
                if (currentWorkId != null) {
                    CommunityCommentComposer(
                        draft = commentDraft,
                        onDraftChange = { commentDraft = it },
                        placeholder = androidStringResource(ForkR.string.community_reader_comment_hint),
                        avatarHandle = viewerHandle,
                        markSpoiler = markSpoiler,
                        onToggleSpoiler = { markSpoiler = !markSpoiler },
                        isSubmitting = isSubmitting,
                        onSubmit = {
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
                                        comments = (listOf(posted) + comments).distinctBy { it.id }
                                        commentDraft = ""
                                        markSpoiler = false
                                    }
                                } finally {
                                    isSubmitting = false
                                }
                            }
                        },
                    )
                }
            } else {
                Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    CommunityAuthPromptCard(
                        onSignIn = { GlcSyncAuthLauncher.startSignIn(context, context.appGraph.syncCoordinator) },
                        onSignUp = { GlcSyncAuthLauncher.startSignUp(context, context.appGraph.syncCoordinator) },
                    )
                }
            }
        }
    }
}
