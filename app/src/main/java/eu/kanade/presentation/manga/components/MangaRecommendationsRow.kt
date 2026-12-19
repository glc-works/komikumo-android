package eu.kanade.presentation.manga.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import mihon.app.di.appGraph
import mihon.feature.manga.MangaRecommendation
import mihon.feature.social.CatalogContributionMapper
import tachiyomi.domain.manga.model.Manga
import mihon.i18n.fork.R as ForkR

/**
 * 3-column grid of similar/recommended manga fetched lazily from AniList for the `Similar` tab.
 * Strictly blocks Private Vault and NSFW titles from making external metadata requests.
 */
@Composable
fun MangaSimilarSection(
    manga: Manga,
    onRecommendationClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val profileState by context.appGraph.profileManager.state.collectAsState()
    if (!CatalogContributionMapper.isPublicIndexableManga(manga, profileState.activeProfile)) return

    val service = remember { context.appGraph.mangaRecommendationsService }
    var recommendations by remember(manga.id, manga.title) { mutableStateOf<List<MangaRecommendation>>(emptyList()) }
    var isLoading by remember(manga.id, manga.title) { mutableStateOf(false) }

    LaunchedEffect(manga.id, manga.title) {
        if (manga.title.length < 2) return@LaunchedEffect
        isLoading = true
        try {
            recommendations = service.getRecommendations(manga.title)
        } finally {
            isLoading = false
        }
    }

    MangaSimilarGridContent(
        recommendations = recommendations,
        isLoading = isLoading,
        onRecommendationClick = onRecommendationClick,
        modifier = modifier,
    )
}

@Composable
internal fun MangaSimilarGridContent(
    recommendations: List<MangaRecommendation>,
    isLoading: Boolean,
    onRecommendationClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (isLoading && recommendations.isEmpty()) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .padding(vertical = 36.dp),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator()
        }
        return
    }

    if (recommendations.isEmpty()) {
        Text(
            text = stringResource(ForkR.string.manga_recommendations_empty),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 32.dp),
        )
        return
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        recommendations.chunked(3).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                rowItems.forEach { rec ->
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(MaterialTheme.shapes.small)
                            .clickable { onRecommendationClick(rec.title) },
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        AsyncImage(
                            model = rec.coverUrl,
                            contentDescription = rec.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(2f / 3f)
                                .clip(MaterialTheme.shapes.small),
                        )
                        Text(
                            text = rec.title,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (rec.meanScore != null && rec.meanScore > 0) {
                            Text(
                                text = "★ ${rec.meanScore}%",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                            )
                        }
                    }
                }
                repeat(3 - rowItems.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}
