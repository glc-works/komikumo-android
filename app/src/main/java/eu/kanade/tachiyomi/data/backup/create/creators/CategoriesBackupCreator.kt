package eu.kanade.tachiyomi.data.backup.create.creators

import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.backupCategoryMapper
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category

@Inject
class CategoriesBackupCreator(
    private val getCategories: GetCategories,
) {

    suspend operator fun invoke(allowedCategoryIds: Set<Long>? = null): List<BackupCategory> {
        return getCategories.await()
            .filterNot(Category::isSystemCategory)
            .filter { allowedCategoryIds == null || it.id in allowedCategoryIds }
            .map(backupCategoryMapper)
    }
}
