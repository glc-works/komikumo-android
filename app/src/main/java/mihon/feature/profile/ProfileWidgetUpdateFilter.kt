package mihon.feature.profile

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.updates.model.UpdatesWithRelations
import tachiyomi.presentation.widget.WidgetUpdateFilter

/**
 * Strips manga belonging to any custom/private/hidden/NSFW profile category from homescreen and
 * lockscreen widgets so vault covers never leak outside the app even when a vault is unlocked.
 */
@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class ProfileWidgetUpdateFilter(
    private val profileManager: ProfileManager,
    private val categoryRepository: CategoryRepository,
) : WidgetUpdateFilter {

    override suspend fun filterVisible(updates: List<UpdatesWithRelations>): List<UpdatesWithRelations> {
        if (updates.isEmpty()) return updates
        val claimedCategoryIds = profileManager.state.value.claimedCustomCategoryIds
        if (claimedCategoryIds.isEmpty()) return updates

        val mangaIds = updates.map { it.mangaId }.distinct()
        val categoriesByManga = buildMap {
            for (chunk in mangaIds.chunked(SQLITE_IN_CHUNK_SIZE)) {
                putAll(categoryRepository.getCategoriesByMangaIds(chunk))
            }
        }
        return updates.filter { update ->
            val catIds = categoriesByManga[update.mangaId].orEmpty().map { it.id }
            catIds.none { it in claimedCategoryIds }
        }
    }

    companion object {
        private const val SQLITE_IN_CHUNK_SIZE = 500
    }
}
