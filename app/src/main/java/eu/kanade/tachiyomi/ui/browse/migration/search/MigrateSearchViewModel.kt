package eu.kanade.tachiyomi.ui.browse.migration.search

import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchItemResult
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchViewModel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import mihon.feature.migration.SmartMigrationRanker
import mihon.feature.social.CatalogContributionBridge
import mihon.feature.social.MsyncCloudClient
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.source.service.SourceManager

@AssistedInject
class MigrateSearchViewModel(
    @Assisted val mangaId: Long,
    sourcePreferences: SourcePreferences,
    extensionManager: ExtensionManager,
    networkToLocalManga: NetworkToLocalManga,
    getManga: GetManga,
    preferences: SourcePreferences,
    private val sourceManager: SourceManager,
    private val msyncCloudClient: MsyncCloudClient,
    private val catalogContributionBridge: CatalogContributionBridge,
) : SearchViewModel(
    sourcePreferences = sourcePreferences,
    sourceManager = sourceManager,
    extensionManager = extensionManager,
    networkToLocalManga = networkToLocalManga,
    getManga = getManga,
    preferences = preferences,
) {
    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(mangaId: Long): MigrateSearchViewModel
    }

    private val migrationSources by lazy { sourcePreferences.migrationSources.get() }

    @Volatile
    private var rankedMigrationSources: List<Long>? = null

    private fun activeSourceOrder(): List<Long> = rankedMigrationSources ?: migrationSources

    override val sortComparator = { map: Map<Source, SearchItemResult> ->
        val order = activeSourceOrder()
        compareBy<Source>(
            { (map[it] as? SearchItemResult.Success)?.isEmpty ?: true },
            { order.indexOf(it.id).let { idx -> if (idx >= 0) idx else Int.MAX_VALUE } },
        )
    }

    init {
        viewModelScope.launch {
            val manga = getManga.await(mangaId)!!
            updateState {
                it.copy(
                    from = manga,
                    searchQuery = manga.title,
                )
            }
            val workId = catalogContributionBridge.cachedWorkIdForManga(manga)
            if (workId != null && msyncCloudClient.isEnabled()) {
                val details = withTimeoutOrNull(2500L) {
                    runCatching { msyncCloudClient.fetchWorkDetails(workId) }.getOrNull()
                }
                val availability = details?.sourceAvailability.orEmpty()
                if (availability.isNotEmpty()) {
                    rankedMigrationSources = SmartMigrationRanker.rankSourceIds(
                        installedSourceIds = migrationSources,
                        availability = availability,
                        excludeSourceId = manga.source,
                    )
                }
            }
            search()
        }
    }

    override suspend fun getEnabledSources(): List<Source> {
        return activeSourceOrder().mapNotNull { sourceManager.get(it) }
    }
}
