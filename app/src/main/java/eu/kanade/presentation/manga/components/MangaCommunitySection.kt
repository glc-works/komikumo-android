package eu.kanade.presentation.manga.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import mihon.feature.common.MsyncCard
import mihon.feature.migration.FallbackSourceResolver
import mihon.feature.social.CatalogContributionMapper
import mihon.feature.social.CloudComment
import mihon.feature.social.CloudCommentSort
import mihon.feature.social.CloudReview
import mihon.feature.social.CloudWorkSummary
import mihon.feature.sync.GlcSyncAuthLauncher
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Block
import mihon.icons.materialsymbols.rounded.Delete
import mihon.icons.materialsymbols.rounded.Favorite
import mihon.icons.materialsymbols.roundedfilled.Favorite
import mihon.sync.model.CanonicalMetadataMapper
import tachiyomi.domain.manga.model.Manga
import tachiyomi.presentation.core.util.collectAsState
import androidx.compose.runtime.collectAsState as collectFlowAsState
import mihon.i18n.fork.R as ForkR

/**
 * Compact 1-tap banner shown on Manga Detail when the user has linked a fallback source binding.
 */
@Composable
fun MangaFallbackSourceBanner(
    mangaId: Long,
    onOpenFallback: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val profileState by context.appGraph.profileManager.state.collectFlowAsState()
    val activeProfileId = profileState.activeProfile.profileId
    val primaryFallback = remember(activeProfileId, mangaId) {
        val bindings = context.appGraph.fallbackSourceBindingStore.getBindings(activeProfileId, mangaId)
        FallbackSourceResolver.selectPrimaryFallback(bindings)
    } ?: return

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(ForkR.string.manga_fallback_sources_title, primaryFallback.sourceName),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { onOpenFallback(primaryFallback.title) }) {
                Text(text = stringResource(ForkR.string.manga_fallback_sources_action))
            }
        }
    }
}

/**
 * Reusable 1-tap opt-in card shown when Community Catalog is disabled (non-Vault profiles only).
 * Makes zero network requests until the user explicitly taps Enable.
 */
@Composable
fun CommunityOptInCard(
    onEnable: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MsyncCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(ForkR.string.community_optin_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(ForkR.string.community_optin_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FilledTonalButton(onClick = onEnable) {
                Text(text = stringResource(ForkR.string.community_optin_enable))
            }
        }
    }
}

/**
 * Reusable 1-tap GLC ID Sign-In + Create Free GLC ID (500 MB) CTA for community write actions.
 */
@Composable
fun CommunityAuthPromptCard(
    onSignIn: () -> Unit,
    onSignUp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(ForkR.string.community_signin_required),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(ForkR.string.glc_ecosystem_benefit_caption),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onSignUp,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = stringResource(ForkR.string.glc_free_signup_short),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                OutlinedButton(
                    onClick = onSignIn,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = stringResource(ForkR.string.more_sync_card_sign_in_action),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Shared comment item card with spoiler tap-to-reveal, 1-tap Upvote toggle, own Delete, and Report.
 */
@Composable
fun CommunityCommentCard(
    comment: CloudComment,
    isRevealed: Boolean,
    isReported: Boolean,
    canInteract: Boolean,
    onRevealSpoiler: () -> Unit,
    onToggleVote: () -> Unit,
    onDelete: () -> Unit,
    onReport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hidden = comment.isSpoiler && !isRevealed
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = hidden) { onRevealSpoiler() },
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = buildString {
                        append(comment.authorHandle)
                        if (comment.chapterNumber != null) {
                            append(" · Ch. ")
                            append(formatChapterNumber(comment.chapterNumber))
                        }
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = if (hidden) {
                    stringResource(ForkR.string.community_spoiler_reveal)
                } else {
                    comment.body
                },
                style = MaterialTheme.typography.bodySmall,
                fontStyle = if (hidden) FontStyle.Italic else FontStyle.Normal,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(
                    enabled = canInteract,
                    onClick = onToggleVote,
                ) {
                    Icon(
                        imageVector = if (comment.viewerLiked) {
                            MaterialSymbols.RoundedFilled.Favorite
                        } else {
                            MaterialSymbols.Rounded.Favorite
                        },
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = if (comment.viewerLiked) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = comment.likeCount.toString(),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                if (canInteract && comment.isOwn) {
                    TextButton(onClick = onDelete) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Delete,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(ForkR.string.community_delete_action),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                } else if (canInteract) {
                    TextButton(
                        enabled = !isReported,
                        onClick = onReport,
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Block,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        val reportLabelRes = if (isReported) {
                            ForkR.string.community_reported_label
                        } else {
                            ForkR.string.community_report_action
                        }
                        Text(
                            text = stringResource(reportLabelRes),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }
    }
}

internal fun formatChapterNumber(chapterNumber: Double): String {
    val asLong = chapterNumber.toLong()
    return if (chapterNumber == asLong.toDouble()) asLong.toString() else chapterNumber.toString()
}

/**
 * Opt-in Steam/Webtoon-style community section backed by `glc-works/msync-cloud`.
 * Makes zero network requests unless enabled, shows a 1-tap opt-in card when disabled on
 * non-Vault profiles, and strictly blocks Private Vault (NSFW) profiles from ever resolving
 * or publishing titles.
 */
@Composable
fun MangaCommunitySection(
    manga: Manga,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val enabled by context.appGraph.syncPreferences.communityCatalogEnabled.collectAsState()
    val profileState by context.appGraph.profileManager.state.collectFlowAsState()
    if (!CatalogContributionMapper.isPublicIndexableManga(manga, profileState.activeProfile)) return

    if (!enabled) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            CommunityOptInCard(
                onEnable = { context.appGraph.syncPreferences.communityCatalogEnabled.set(true) },
            )
        }
        return
    }

    val client = remember { context.appGraph.msyncCloudClient }
    val scope = rememberCoroutineScope()
    var summary by remember(manga.id) { mutableStateOf<CloudWorkSummary?>(null) }
    var reviews by remember(manga.id) { mutableStateOf<List<CloudReview>>(emptyList()) }
    var comments by remember(manga.id) { mutableStateOf<List<CloudComment>>(emptyList()) }
    var revealedSpoilers by remember(manga.id) { mutableStateOf(emptySet<String>()) }
    var reportedIds by remember(manga.id) { mutableStateOf(emptySet<String>()) }
    var commentDraft by remember(manga.id) { mutableStateOf("") }
    var chapterInput by remember(manga.id) { mutableStateOf("") }
    var chapterFilter by remember(manga.id) { mutableStateOf("") }
    var sortMode by remember(manga.id) { mutableStateOf(CloudCommentSort.TOP) }
    var markSpoiler by remember(manga.id) { mutableStateOf(false) }
    var selectedStars by remember(manga.id) { mutableIntStateOf(0) }
    var isSubmitting by remember { mutableStateOf(false) }

    LaunchedEffect(manga.id, manga.title, enabled) {
        val fingerprint = CanonicalMetadataMapper.buildFingerprint(manga) ?: return@LaunchedEffect
        val resolved = client.resolveWork(
            title = manga.title,
            author = manga.author,
            fingerprint = fingerprint,
            synopsis = manga.description?.trim()?.take(2000)?.ifEmpty { null },
            status = CatalogContributionMapper.mapMangaStatus(manga.status.code.toLong()),
            coverUrl = CatalogContributionMapper.safeHttpsCoverUrl(manga.thumbnailUrl),
        )
        summary = resolved
        selectedStars = resolved?.userRating ?: 0
        if (resolved != null) {
            reviews = client.fetchReviews(resolved.workId)
            comments = client.fetchComments(resolved.workId, sort = sortMode)
        }
    }

    LaunchedEffect(summary?.workId, chapterFilter, sortMode) {
        val workId = summary?.workId ?: return@LaunchedEffect
        val filterCh = chapterFilter.trim().toDoubleOrNull()
        comments = client.fetchComments(workId, chapterNumber = filterCh, sort = sortMode)
    }

    val currentSummary = summary ?: return
    val hasAuth = client.hasAuthToken()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        HorizontalDivider()
        Text(
            text = stringResource(ForkR.string.community_section_title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (currentSummary.ratingCount > 0) {
                    stringResource(
                        ForkR.string.community_ratings_summary,
                        currentSummary.averageRating,
                        currentSummary.ratingCount,
                    )
                } else {
                    stringResource(ForkR.string.community_no_ratings)
                },
                style = MaterialTheme.typography.bodyMedium,
            )

            if (hasAuth) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    for (star in 1..5) {
                        IconButton(
                            enabled = !isSubmitting,
                            modifier = Modifier.size(32.dp),
                            onClick = {
                                selectedStars = star
                                scope.launch {
                                    isSubmitting = true
                                    try {
                                        client.submitRating(currentSummary.workId, star)?.let { summary = it }
                                    } finally {
                                        isSubmitting = false
                                    }
                                }
                            },
                        ) {
                            Text(
                                text = if (star <= selectedStars) "★" else "☆",
                                style = MaterialTheme.typography.titleMedium,
                                color = if (star <= selectedStars) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }
                }
            }
        }

        if (reviews.isNotEmpty()) {
            Text(
                text = stringResource(ForkR.string.community_reviews_title),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            reviews.take(3).forEach { review ->
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "${review.authorHandle} · ${"★".repeat(review.stars.coerceIn(1, 5))}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = review.review,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }

        if (hasAuth) {
            OutlinedTextField(
                value = commentDraft,
                onValueChange = { commentDraft = it },
                placeholder = { Text(stringResource(ForkR.string.community_comment_hint)) },
                maxLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = chapterInput,
                    onValueChange = { next ->
                        if (next.length <= 8 && next.all { it.isDigit() || it == '.' }) {
                            chapterInput = next
                        }
                    },
                    placeholder = { Text(stringResource(ForkR.string.community_chapter_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = markSpoiler,
                    onClick = { markSpoiler = !markSpoiler },
                    label = { Text(stringResource(ForkR.string.community_mark_spoiler)) },
                )
                TextButton(
                    enabled = !isSubmitting && commentDraft.isNotBlank(),
                    onClick = {
                        val draft = commentDraft
                        val spoiler = markSpoiler
                        val chapterNum = chapterInput.trim().toDoubleOrNull()
                        scope.launch {
                            isSubmitting = true
                            try {
                                val posted = client.postComment(
                                    workId = currentSummary.workId,
                                    body = draft,
                                    chapterNumber = chapterNum,
                                    isSpoiler = spoiler,
                                )
                                if (posted != null) {
                                    comments = listOf(posted) + comments
                                    commentDraft = ""
                                    chapterInput = ""
                                    markSpoiler = false
                                }
                            } finally {
                                isSubmitting = false
                            }
                        }
                    },
                ) {
                    Text(stringResource(ForkR.string.community_post_action))
                }
            }
        } else {
            CommunityAuthPromptCard(
                onSignIn = { GlcSyncAuthLauncher.startSignIn(context, context.appGraph.syncCoordinator) },
                onSignUp = { GlcSyncAuthLauncher.startSignUp(context, context.appGraph.syncCoordinator) },
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = sortMode == CloudCommentSort.TOP,
                onClick = { sortMode = CloudCommentSort.TOP },
                label = { Text(stringResource(ForkR.string.community_sort_top)) },
            )
            FilterChip(
                selected = sortMode == CloudCommentSort.NEW,
                onClick = { sortMode = CloudCommentSort.NEW },
                label = { Text(stringResource(ForkR.string.community_sort_new)) },
            )
            OutlinedTextField(
                value = chapterFilter,
                onValueChange = { next ->
                    if (next.length <= 8 && next.all { it.isDigit() || it == '.' }) {
                        chapterFilter = next
                    }
                },
                placeholder = { Text(stringResource(ForkR.string.community_chapter_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
            )
        }

        if (comments.isEmpty()) {
            Text(
                text = stringResource(ForkR.string.community_empty_comments),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            comments.take(10).forEach { comment ->
                CommunityCommentCard(
                    comment = comment,
                    isRevealed = comment.id in revealedSpoilers,
                    isReported = comment.id in reportedIds,
                    canInteract = hasAuth,
                    onRevealSpoiler = { revealedSpoilers = revealedSpoilers + comment.id },
                    onToggleVote = {
                        scope.launch {
                            val res = client.toggleCommentVote(currentSummary.workId, comment.id) ?: return@launch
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
                        scope.launch {
                            if (client.deleteComment(currentSummary.workId, comment.id)) {
                                comments = comments.filterNot { it.id == comment.id }
                            }
                        }
                    },
                    onReport = {
                        scope.launch {
                            val res = client.reportComment(currentSummary.workId, comment.id) ?: return@launch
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
}
