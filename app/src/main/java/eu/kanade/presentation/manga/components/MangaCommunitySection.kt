package eu.kanade.presentation.manga.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.util.system.toast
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
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.Delete
import mihon.icons.materialsymbols.rounded.Favorite
import mihon.icons.materialsymbols.rounded.FilterList
import mihon.icons.materialsymbols.rounded.MoreVert
import mihon.icons.materialsymbols.roundedfilled.Favorite
import mihon.icons.materialsymbols.roundedfilled.VisibilityOff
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

@Composable
internal fun CommunityAvatar(
    handle: String,
    size: Dp = 36.dp,
    isSelf: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val (bg, fg) = if (isSelf) {
        scheme.primaryContainer to scheme.onPrimaryContainer
    } else {
        when (handle.trim().lowercase().hashCode().and(Int.MAX_VALUE) % 3) {
            0 -> scheme.primaryContainer to scheme.onPrimaryContainer
            1 -> scheme.secondaryContainer to scheme.onSecondaryContainer
            else -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        }
    }
    Surface(
        modifier = modifier.size(size),
        shape = CircleShape,
        color = bg,
        contentColor = fg,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = authorInitial(handle),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun CommunityPillToggle(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    onTrailingClick: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val bg = if (selected) scheme.secondaryContainer else scheme.surface
    val fg = if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant
    val border = if (selected) null else BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.7f))

    Surface(
        modifier = modifier
            .clip(CircleShape)
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = bg,
        contentColor = fg,
        border = border,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
            )
            if (trailingIcon != null) {
                Icon(
                    imageVector = trailingIcon,
                    contentDescription = stringResource(ForkR.string.community_clear_action),
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .clickable { (onTrailingClick ?: onClick).invoke() },
                )
            }
        }
    }
}

/**
 * X-style inline comment composer with circular avatar, borderless multiline text field,
 * compact on-demand chapter tag pill, spoiler toggle, and pill-shaped Post button.
 */
@Composable
fun CommunityCommentComposer(
    draft: String,
    onDraftChange: (String) -> Unit,
    placeholder: String,
    avatarHandle: String,
    markSpoiler: Boolean,
    onToggleSpoiler: () -> Unit,
    isSubmitting: Boolean,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
    chapterInput: String? = null,
    onChapterInputChange: ((String) -> Unit)? = null,
) {
    var showChapterEditor by remember { mutableStateOf(false) }
    val hasChapter = !chapterInput.isNullOrBlank()
    val scheme = MaterialTheme.colorScheme

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        CommunityAvatar(
            handle = avatarHandle,
            size = 36.dp,
            isSelf = true,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BasicTextField(
                value = draft,
                onValueChange = onDraftChange,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = scheme.onSurface),
                cursorBrush = SolidColor(scheme.primary),
                minLines = 2,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { innerTextField ->
                    Box(modifier = Modifier.fillMaxWidth()) {
                        if (draft.isEmpty()) {
                            Text(
                                text = placeholder,
                                style = MaterialTheme.typography.bodyMedium,
                                color = scheme.onSurfaceVariant.copy(alpha = 0.75f),
                            )
                        }
                        innerTextField()
                    }
                },
            )

            AnimatedVisibility(visible = onChapterInputChange != null && (showChapterEditor || hasChapter)) {
                Surface(
                    shape = CircleShape,
                    color = scheme.surfaceContainerHigh,
                    contentColor = scheme.onSurface,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Ch.",
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant,
                        )
                        BasicTextField(
                            value = chapterInput.orEmpty(),
                            onValueChange = { next ->
                                sanitizeChapterInput(next)?.let { onChapterInputChange?.invoke(it) }
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.labelLarge.copy(color = scheme.onSurface),
                            cursorBrush = SolidColor(scheme.primary),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.widthIn(min = 48.dp, max = 96.dp),
                            decorationBox = { inner ->
                                Box {
                                    if (chapterInput.isNullOrEmpty()) {
                                        Text(
                                            text = "#",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = scheme.onSurfaceVariant.copy(alpha = 0.6f),
                                        )
                                    }
                                    inner()
                                }
                            },
                        )
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Close,
                            contentDescription = stringResource(ForkR.string.community_clear_action),
                            tint = scheme.onSurfaceVariant,
                            modifier = Modifier
                                .size(16.dp)
                                .clip(CircleShape)
                                .clickable {
                                    onChapterInputChange?.invoke("")
                                    showChapterEditor = false
                                },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (onChapterInputChange != null && !showChapterEditor && !hasChapter) {
                    CommunityPillToggle(
                        label = stringResource(ForkR.string.community_tag_chapter_action),
                        selected = false,
                        onClick = { showChapterEditor = true },
                    )
                }
                CommunityPillToggle(
                    label = stringResource(ForkR.string.community_mark_spoiler),
                    selected = markSpoiler,
                    leadingIcon = MaterialSymbols.RoundedFilled.VisibilityOff,
                    onClick = onToggleSpoiler,
                )
                Spacer(modifier = Modifier.weight(1f))
                Button(
                    enabled = !isSubmitting && draft.isNotBlank(),
                    onClick = {
                        showChapterEditor = false
                        onSubmit()
                    },
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    Text(
                        text = stringResource(ForkR.string.community_post_action),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

/**
 * X-style timeline tab bar (`Top` / `Newest`) with an optional on-demand chapter filter chip.
 */
@Composable
fun CommunitySortFilterBar(
    sortMode: CloudCommentSort,
    onSortChange: (CloudCommentSort) -> Unit,
    modifier: Modifier = Modifier,
    chapterFilter: String? = null,
    onChapterFilterChange: ((String) -> Unit)? = null,
) {
    var filterExpanded by remember { mutableStateOf(false) }
    val hasFilter = !chapterFilter.isNullOrBlank()
    val scheme = MaterialTheme.colorScheme

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            CommunitySortTab(
                label = stringResource(ForkR.string.community_sort_top),
                selected = sortMode == CloudCommentSort.TOP,
                onClick = { onSortChange(CloudCommentSort.TOP) },
            )
            CommunitySortTab(
                label = stringResource(ForkR.string.community_sort_new),
                selected = sortMode == CloudCommentSort.NEW,
                onClick = { onSortChange(CloudCommentSort.NEW) },
            )
            Spacer(modifier = Modifier.weight(1f))
            if (onChapterFilterChange != null) {
                CommunityPillToggle(
                    label = if (hasFilter) {
                        "Ch. ${chapterFilter.orEmpty().trim()}"
                    } else {
                        stringResource(ForkR.string.community_filter_chapter_action)
                    },
                    selected = hasFilter || filterExpanded,
                    leadingIcon = MaterialSymbols.Rounded.FilterList,
                    trailingIcon = if (hasFilter) MaterialSymbols.Rounded.Close else null,
                    onClick = { filterExpanded = !filterExpanded },
                    onTrailingClick = {
                        onChapterFilterChange("")
                        filterExpanded = false
                    },
                )
            }
        }

        AnimatedVisibility(visible = onChapterFilterChange != null && filterExpanded) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 10.dp),
                shape = CircleShape,
                color = scheme.surfaceContainerHigh,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.FilterList,
                        contentDescription = null,
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    BasicTextField(
                        value = chapterFilter.orEmpty(),
                        onValueChange = { next ->
                            sanitizeChapterInput(next)?.let { onChapterFilterChange?.invoke(it) }
                        },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall.copy(color = scheme.onSurface),
                        cursorBrush = SolidColor(scheme.primary),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f),
                        decorationBox = { inner ->
                            Box(modifier = Modifier.fillMaxWidth()) {
                                if (chapterFilter.isNullOrEmpty()) {
                                    Text(
                                        text = stringResource(ForkR.string.community_chapter_filter_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = scheme.onSurfaceVariant.copy(alpha = 0.75f),
                                    )
                                }
                                inner()
                            }
                        },
                    )
                    Icon(
                        imageVector = MaterialSymbols.Rounded.Close,
                        contentDescription = stringResource(ForkR.string.community_clear_action),
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .clickable {
                                onChapterFilterChange?.invoke("")
                                filterExpanded = false
                            },
                    )
                }
            }
        }

        HorizontalDivider(
            thickness = 0.5.dp,
            color = scheme.outlineVariant.copy(alpha = 0.5f),
        )
    }
}

@Composable
private fun CommunitySortTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        Spacer(modifier = Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .width(32.dp)
                .height(3.dp)
                .background(
                    color = if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surface.copy(alpha = 0f)
                    },
                    shape = CircleShape,
                ),
        )
    }
}

/**
 * Shared X-style timeline post with circular avatar, handle + relative timestamp + chapter badge,
 * spoiler tap-to-reveal pill, compact heart toggle, and overflow menu for own Delete / Report.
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
    showDivider: Boolean = true,
) {
    val hidden = comment.isSpoiler && !isRevealed
    val scheme = MaterialTheme.colorScheme
    val relativeTime = remember(comment.createdAtMs) {
        formatRelativeCommentTime(comment.createdAtMs)
    }
    var menuExpanded by remember(comment.id) { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            CommunityAvatar(
                handle = comment.authorHandle,
                size = 36.dp,
                isSelf = comment.isOwn,
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = comment.authorHandle,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (relativeTime != null) {
                            Text(
                                text = "· $relativeTime",
                                style = MaterialTheme.typography.labelMedium,
                                color = scheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                        if (comment.chapterNumber != null) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = scheme.surfaceContainerHigh,
                                contentColor = scheme.onSurfaceVariant,
                            ) {
                                Text(
                                    text = "Ch. ${formatChapterNumber(comment.chapterNumber)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    if (canInteract) {
                        Box {
                            IconButton(
                                onClick = { menuExpanded = true },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.MoreVert,
                                    contentDescription = stringResource(ForkR.string.community_comment_options),
                                    tint = scheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false },
                            ) {
                                if (comment.isOwn) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(ForkR.string.community_delete_action)) },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = MaterialSymbols.Rounded.Delete,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        },
                                        onClick = {
                                            menuExpanded = false
                                            onDelete()
                                        },
                                    )
                                } else {
                                    val reportLabelRes = if (isReported) {
                                        ForkR.string.community_reported_label
                                    } else {
                                        ForkR.string.community_report_action
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(reportLabelRes)) },
                                        enabled = !isReported,
                                        leadingIcon = {
                                            Icon(
                                                imageVector = MaterialSymbols.Rounded.Block,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        },
                                        onClick = {
                                            menuExpanded = false
                                            onReport()
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                if (hidden) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = scheme.surfaceContainerHigh,
                        contentColor = scheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onRevealSpoiler),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = MaterialSymbols.RoundedFilled.VisibilityOff,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = stringResource(ForkR.string.community_spoiler_reveal),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                } else {
                    Text(
                        text = comment.body,
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurface,
                    )
                }

                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val likeTint = if (comment.viewerLiked) scheme.primary else scheme.onSurfaceVariant
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(enabled = canInteract, onClick = onToggleVote)
                            .padding(end = 8.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = if (comment.viewerLiked) {
                                MaterialSymbols.RoundedFilled.Favorite
                            } else {
                                MaterialSymbols.Rounded.Favorite
                            },
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = likeTint,
                        )
                        if (comment.likeCount > 0) {
                            Text(
                                text = comment.likeCount.toString(),
                                style = MaterialTheme.typography.labelMedium,
                                color = likeTint,
                            )
                        }
                    }
                    if (isReported) {
                        Text(
                            text = stringResource(ForkR.string.community_reported_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        if (showDivider) {
            HorizontalDivider(
                thickness = 0.5.dp,
                color = scheme.outlineVariant.copy(alpha = 0.5f),
            )
        }
    }
}

internal fun formatChapterNumber(chapterNumber: Double): String {
    val asLong = chapterNumber.toLong()
    return if (chapterNumber == asLong.toDouble()) asLong.toString() else chapterNumber.toString()
}

internal fun authorInitial(handle: String): String {
    val cleaned = handle.trim().trimStart('@')
    val first = cleaned.firstOrNull { it.isLetterOrDigit() }
    return first?.uppercaseChar()?.toString() ?: "?"
}

internal fun formatRelativeCommentTime(
    createdAtMs: Long,
    nowMs: Long = System.currentTimeMillis(),
): String? {
    if (createdAtMs <= 0L) return null
    val diffMs = (nowMs - createdAtMs).coerceAtLeast(0L)
    val minuteMs = 60_000L
    val hourMs = 3_600_000L
    val dayMs = 86_400_000L
    val weekMs = 604_800_000L
    val yearMs = 31_536_000_000L
    return when {
        diffMs < minuteMs -> "now"
        diffMs < hourMs -> "${diffMs / minuteMs}m"
        diffMs < dayMs -> "${diffMs / hourMs}h"
        diffMs < weekMs -> "${diffMs / dayMs}d"
        diffMs < yearMs -> "${diffMs / weekMs}w"
        else -> "${diffMs / yearMs}y"
    }
}

internal fun sanitizeChapterInput(raw: String): String? {
    if (raw.length > 8) return null
    if (!raw.all { it.isDigit() || it == '.' }) return null
    if (raw.count { it == '.' } > 1) return null
    return raw
}

/**
 * Opt-in X-style community section backed by `glc-works/komikumo-cloud`.
 * Makes zero network requests unless enabled, shows a 1-tap opt-in card when disabled on
 * non-Vault profiles, and strictly blocks Private Vault (NSFW) profiles from ever resolving
 * or publishing titles.
 */
@Composable
fun MangaCommunitySection(
    manga: Manga,
    modifier: Modifier = Modifier,
    showTopDivider: Boolean = true,
) {
    val context = LocalContext.current
    val enabled by context.appGraph.syncPreferences.communityCatalogEnabled.collectAsState()
    val profileState by context.appGraph.profileManager.state.collectFlowAsState()
    val syncStatus by context.appGraph.syncCoordinator.status.collectFlowAsState()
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
        }
    }

    LaunchedEffect(summary?.workId, chapterFilter, sortMode) {
        val workId = summary?.workId ?: return@LaunchedEffect
        val filterCh = chapterFilter.trim().toDoubleOrNull()
        comments = client.fetchComments(workId, chapterNumber = filterCh, sort = sortMode)
            .distinctBy { it.id }
    }

    val currentSummary = summary ?: return
    val hasAuth = client.hasAuthToken()
    val scheme = MaterialTheme.colorScheme
    val viewerHandle = syncStatus.accountLabel.ifBlank { "U" }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = if (showTopDivider) 8.dp else 0.dp, bottom = 24.dp),
    ) {
        if (showTopDivider) {
            HorizontalDivider(
                thickness = 0.5.dp,
                color = scheme.outlineVariant.copy(alpha = 0.6f),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(ForkR.string.community_section_title),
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
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )

                if (hasAuth) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        for (star in 1..5) {
                            IconButton(
                                enabled = !isSubmitting,
                                modifier = Modifier.size(28.dp),
                                onClick = {
                                    val previousStars = selectedStars
                                    selectedStars = star
                                    scope.launch {
                                        isSubmitting = true
                                        try {
                                            val updated = client.submitRating(currentSummary.workId, star)
                                            if (updated != null) {
                                                summary = updated
                                            } else {
                                                selectedStars = previousStars
                                                context.toast(context.getString(ForkR.string.community_action_failed))
                                            }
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
                                        scheme.primary
                                    } else {
                                        scheme.onSurfaceVariant
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (reviews.isNotEmpty()) {
            HorizontalDivider(
                thickness = 0.5.dp,
                color = scheme.outlineVariant.copy(alpha = 0.5f),
            )
            Text(
                text = stringResource(ForkR.string.community_reviews_title),
                style = MaterialTheme.typography.labelMedium,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp),
            )
            reviews.take(3).forEach { review ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    CommunityAvatar(handle = review.authorHandle, size = 32.dp)
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = review.authorHandle,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "★".repeat(review.stars.coerceIn(1, 5)),
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.primary,
                            )
                        }
                        Text(
                            text = review.review,
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurface,
                        )
                    }
                }
            }
        }

        HorizontalDivider(
            thickness = 0.5.dp,
            color = scheme.outlineVariant.copy(alpha = 0.5f),
        )

        if (hasAuth) {
            CommunityCommentComposer(
                draft = commentDraft,
                onDraftChange = { commentDraft = it },
                placeholder = stringResource(ForkR.string.community_comment_hint),
                avatarHandle = viewerHandle,
                markSpoiler = markSpoiler,
                onToggleSpoiler = { markSpoiler = !markSpoiler },
                isSubmitting = isSubmitting,
                chapterInput = chapterInput,
                onChapterInputChange = { chapterInput = it },
                onSubmit = {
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
                                comments = (listOf(posted) + comments).distinctBy { it.id }
                                commentDraft = ""
                                chapterInput = ""
                                markSpoiler = false
                            } else {
                                context.toast(context.getString(ForkR.string.community_action_failed))
                            }
                        } finally {
                            isSubmitting = false
                        }
                    }
                },
            )
        } else {
            Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                CommunityAuthPromptCard(
                    onSignIn = { GlcSyncAuthLauncher.startSignIn(context, context.appGraph.syncCoordinator) },
                    onSignUp = { GlcSyncAuthLauncher.startSignUp(context, context.appGraph.syncCoordinator) },
                )
            }
        }

        HorizontalDivider(
            thickness = 0.5.dp,
            color = scheme.outlineVariant.copy(alpha = 0.5f),
        )

        CommunitySortFilterBar(
            sortMode = sortMode,
            onSortChange = { sortMode = it },
            chapterFilter = chapterFilter,
            onChapterFilterChange = { chapterFilter = it },
        )

        if (comments.isEmpty()) {
            Text(
                text = stringResource(ForkR.string.community_empty_comments),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 28.dp),
            )
        } else {
            val visibleComments = comments.take(10)
            visibleComments.forEachIndexed { index, comment ->
                CommunityCommentCard(
                    comment = comment,
                    isRevealed = comment.id in revealedSpoilers,
                    isReported = comment.id in reportedIds,
                    canInteract = hasAuth,
                    showDivider = index < visibleComments.lastIndex,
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
