package mihon.feature.discovery

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import mihon.feature.manga.MangaRecommendation
import mihon.feature.manga.MangaRecommendationsService
import mihon.feature.profile.ProfileManager
import mihon.feature.profile.ProfileState
import mihon.feature.social.CloudRankedWorkEntry
import mihon.feature.social.MsyncCloudClient
import tachiyomi.core.common.preference.PreferenceStore

@Immutable
data class SeedRecommendationShelf(
    val seedTitle: String,
    val items: List<MangaRecommendation>,
)

@Immutable
data class ForYouUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val isVaultBlocked: Boolean = false,
    val hasError: Boolean = false,
    val personaTags: List<String> = emptyList(),
    val availableGenres: List<String> = emptyList(),
    val selectedGenre: String? = null,
    val topGenrePicks: List<MangaRecommendation> = emptyList(),
    val seedShelves: List<SeedRecommendationShelf> = emptyList(),
    val trendingPicks: List<MangaRecommendation> = emptyList(),
    val dismissedCount: Int = 0,
) {
    val hasAnyContent: Boolean
        get() = topGenrePicks.isNotEmpty() || seedShelves.isNotEmpty() || trendingPicks.isNotEmpty()
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class ForYouViewModel(
    private val readingInsightsProvider: ReadingInsightsProvider,
    private val recommendationsService: MangaRecommendationsService,
    private val msyncCloudClient: MsyncCloudClient,
    private val profileManager: ProfileManager,
    private val preferenceStore: PreferenceStore,
) : ViewModel() {

    private val _state = MutableStateFlow(ForYouUiState())
    val state: StateFlow<ForYouUiState> = _state.asStateFlow()

    @Volatile
    private var lastProfileId: String? = null

    @Volatile
    private var lastSnapshot: ProfileReadingSnapshot? = null

    @Volatile
    private var rawTopGenrePicks: List<MangaRecommendation> = emptyList()

    @Volatile
    private var rawSeedShelves: List<SeedRecommendationShelf> = emptyList()

    @Volatile
    private var rawTrendingPicks: List<MangaRecommendation> = emptyList()

    private var fetchJob: Job? = null

    init {
        viewModelScope.launch {
            profileManager.state.collectLatest { profileState ->
                val newProfileId = profileState.activeProfile.profileId
                val profileChanged = lastProfileId != null && lastProfileId != newProfileId
                lastProfileId = newProfileId
                val effectiveGenre = if (profileChanged) null else _state.value.selectedGenre
                loadForProfile(
                    profileState = profileState,
                    selectedGenre = effectiveGenre,
                    forceRefresh = false,
                )
            }
        }
    }

    fun selectGenre(genre: String?) {
        val normalized = genre?.trim()?.takeIf { it.isNotEmpty() }
        val currentState = _state.value
        if (currentState.isVaultBlocked) return
        if (currentState.selectedGenre == normalized && currentState.hasAnyContent) return

        val profileState = profileManager.state.value
        loadForProfile(
            profileState = profileState,
            selectedGenre = normalized,
            forceRefresh = false,
        )
    }

    fun refresh() {
        val profileState = profileManager.state.value
        val active = profileState.activeProfile
        if (active.isNsfwVault || active.isHidden) return
        recommendationsService.clearCache()
        loadForProfile(
            profileState = profileState,
            selectedGenre = _state.value.selectedGenre,
            forceRefresh = true,
        )
    }

    fun dismiss(recId: Long) {
        val profileId = profileManager.activeProfile.profileId
        val pref = dismissedPref(profileId)
        val updated = pref.get() + recId.toString()
        pref.set(updated)
        publishFilteredState(profileId = profileId, dismissedIds = parseIds(updated))
    }

    fun undoDismiss(recId: Long) {
        val profileId = profileManager.activeProfile.profileId
        val pref = dismissedPref(profileId)
        val updated = pref.get() - recId.toString()
        pref.set(updated)
        publishFilteredState(profileId = profileId, dismissedIds = parseIds(updated))
    }

    fun resetDismissed() {
        val profileId = profileManager.activeProfile.profileId
        dismissedPref(profileId).set(emptySet())
        publishFilteredState(profileId = profileId, dismissedIds = emptySet())
    }

    private fun loadForProfile(
        profileState: ProfileState,
        selectedGenre: String?,
        forceRefresh: Boolean,
    ) {
        fetchJob?.cancel()
        val active = profileState.activeProfile
        if (active.isNsfwVault || active.isHidden) {
            lastSnapshot = null
            rawTopGenrePicks = emptyList()
            rawSeedShelves = emptyList()
            rawTrendingPicks = emptyList()
            _state.value = ForYouUiState(
                isLoading = false,
                isRefreshing = false,
                isVaultBlocked = true,
            )
            return
        }

        val hadContent = _state.value.hasAnyContent
        _state.update {
            it.copy(
                isLoading = !hadContent,
                isRefreshing = hadContent || forceRefresh,
                isVaultBlocked = false,
                hasError = false,
                selectedGenre = selectedGenre,
            )
        }

        fetchJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val snapshot = readingInsightsProvider.loadSnapshot(profileState)
                lastSnapshot = snapshot
                val insights = snapshot.insights
                val libraryTitles = snapshot.libraryNormalizedTitles
                val profileId = profileState.activeProfile.profileId
                val dismissedIds = parseIds(dismissedPref(profileId).get())

                val availableGenres = buildList {
                    addAll(insights.topAniListGenres)
                    if (selectedGenre != null && selectedGenre !in this) {
                        add(0, selectedGenre)
                    }
                }.distinct().take(6)

                val effectiveGenreFilter = selectedGenre?.takeIf { it.isNotBlank() }
                val queryGenres = if (effectiveGenreFilter != null) {
                    listOf(effectiveGenreFilter)
                } else {
                    insights.topAniListGenres.take(3)
                }

                val (genrePicks, seedShelves, trendingPicks) = coroutineScope {
                    val genreDeferred = async {
                        if (queryGenres.isEmpty()) {
                            emptyList()
                        } else {
                            recommendationsService.discoverByGenres(
                                genres = queryGenres,
                                excludeNormalizedTitles = libraryTitles,
                                sort = "SCORE_DESC",
                                perPage = 20,
                                forceRefresh = forceRefresh,
                            )
                        }
                    }

                    val seedDeferreds = insights.seedTitles.take(3).map { seed ->
                        async {
                            val items = recommendationsService.getRecommendations(
                                mangaTitle = seed.title,
                                forceRefresh = forceRefresh,
                            )
                            val deduped = MangaRecommendationsService.filterExcludedTitles(items, libraryTitles)
                            SeedRecommendationShelf(seedTitle = seed.title, items = deduped)
                        }
                    }

                    val trendingDeferred = async {
                        recommendationsService.discoverTrending(
                            excludeNormalizedTitles = libraryTitles,
                            perPage = 20,
                            forceRefresh = forceRefresh,
                        )
                    }

                    val cloudRankingsDeferred = async {
                        if (msyncCloudClient.isEnabled()) {
                            runCatching {
                                msyncCloudClient.fetchRankings(
                                    genre = effectiveGenreFilter,
                                    limit = 10,
                                )
                            }.getOrDefault(emptyList())
                        } else {
                            emptyList()
                        }
                    }

                    val anilistTrending = trendingDeferred.await()
                    val cloudBaseUrl = msyncCloudClient.baseUrl().orEmpty()
                    val cloudTrending = cloudRankingsDeferred.await()
                        .mapNotNull { it.toMangaRecommendation(cloudBaseUrl) }
                        .let { MangaRecommendationsService.filterExcludedTitles(it, libraryTitles) }
                    val mergedTrending = mergeRecommendations(
                        primary = cloudTrending,
                        secondary = anilistTrending,
                    )

                    Triple(
                        genreDeferred.await(),
                        seedDeferreds.awaitAll().filter { it.items.isNotEmpty() },
                        mergedTrending,
                    )
                }

                rawTopGenrePicks = genrePicks
                rawSeedShelves = seedShelves
                rawTrendingPicks = trendingPicks

                _state.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        isVaultBlocked = false,
                        hasError = genrePicks.isEmpty() && seedShelves.isEmpty() && trendingPicks.isEmpty(),
                        personaTags = insights.personaTags,
                        availableGenres = availableGenres,
                        selectedGenre = effectiveGenreFilter,
                    )
                }
                publishFilteredState(profileId = profileId, dismissedIds = dismissedIds)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        hasError = !it.hasAnyContent,
                    )
                }
            }
        }
    }

    private fun publishFilteredState(
        profileId: String,
        dismissedIds: Set<Long>,
    ) {
        if (profileManager.activeProfile.profileId != profileId) return
        val activeGenre = _state.value.selectedGenre

        val filteredTop = rawTopGenrePicks.filterNot { it.id in dismissedIds }
        val filteredSeeds = rawSeedShelves.mapNotNull { shelf ->
            val items = shelf.items
                .filterNot { it.id in dismissedIds }
                .filter { rec ->
                    activeGenre == null || rec.genres.any { it.equals(activeGenre, ignoreCase = true) }
                }
            if (items.isEmpty()) null else shelf.copy(items = items)
        }
        val filteredTrending = rawTrendingPicks
            .filterNot { it.id in dismissedIds }
            .filter { rec ->
                activeGenre == null || rec.genres.any { it.equals(activeGenre, ignoreCase = true) }
            }

        _state.update {
            it.copy(
                topGenrePicks = filteredTop,
                seedShelves = filteredSeeds,
                trendingPicks = filteredTrending,
                dismissedCount = dismissedIds.size,
            )
        }
    }

    private fun dismissedPref(profileId: String) =
        preferenceStore.getStringSet("${PREF_DISMISSED_PREFIX}$profileId", emptySet())

    private fun parseIds(raw: Set<String>): Set<Long> =
        raw.mapNotNull { it.toLongOrNull() }.toHashSet()

    companion object {
        private const val PREF_DISMISSED_PREFIX = "mihon_sync_for_you_dismissed_"
    }
}

internal fun CloudRankedWorkEntry.toMangaRecommendation(cloudBaseUrl: String): MangaRecommendation? {
    val title = work.canonicalTitle.trim()
    if (title.isEmpty()) return null
    val stableId = work.externalIds?.anilist
        ?: (-1_000_000L - (work.workId.hashCode().toLong() and 0x7FFF_FFFFL))
    val scorePercent = (work.averageRating * 20.0).toInt().takeIf { work.averageRating > 0.0 }
    val resolvedCoverUrl = resolveCloudCoverUrl(work.coverUrl, cloudBaseUrl)
    return MangaRecommendation(
        id = stableId,
        title = title,
        coverUrl = resolvedCoverUrl,
        meanScore = scorePercent,
        ratingVotes = work.ratingCount,
        genres = work.tags,
        format = "MANGA",
    )
}

internal fun resolveCloudCoverUrl(rawUrl: String?, cloudBaseUrl: String): String? {
    val trimmed = rawUrl?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
        return trimmed
    }
    if (trimmed.startsWith("/")) {
        val base = cloudBaseUrl.trimEnd('/')
        return if (base.isNotEmpty()) "$base$trimmed" else null
    }
    return trimmed
}

internal fun mergeRecommendations(
    primary: List<MangaRecommendation>,
    secondary: List<MangaRecommendation>,
): List<MangaRecommendation> {
    val seenIds = HashSet<Long>(primary.size + secondary.size)
    val seenTitles = HashSet<String>(primary.size + secondary.size)
    val result = ArrayList<MangaRecommendation>(primary.size + secondary.size)
    for (rec in primary) {
        val titleKey = rec.title.lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")
        if (!seenIds.add(rec.id)) continue
        if (titleKey.isNotEmpty() && !seenTitles.add(titleKey)) continue
        result.add(rec)
    }
    for (rec in secondary) {
        val titleKey = rec.title.lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")
        if (rec.id in seenIds) continue
        if (titleKey.isNotEmpty() && titleKey in seenTitles) continue
        seenIds.add(rec.id)
        if (titleKey.isNotEmpty()) seenTitles.add(titleKey)
        result.add(rec)
    }
    return result
}
