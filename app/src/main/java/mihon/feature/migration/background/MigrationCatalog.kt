package mihon.feature.migration.background

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import mihon.core.metro.AppCoroutineScope
import mihon.feature.profile.ProfileManager
import mihon.feature.social.CatalogContributionBridge
import mihon.feature.social.CloudSourceAvailabilityRecord
import mihon.feature.social.MsyncCloudClient
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.manga.model.Manga
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds

/**
 * Tells which sources the community catalog has seen a title on. That's only a hint, so without the catalog the
 * migration goes on without it.
 */
@Inject
@SingleIn(AppScope::class)
class MigrationCatalog(
    @AppCoroutineScope private val scope: CoroutineScope,
    private val bridge: CatalogContributionBridge,
    private val client: MsyncCloudClient,
    private val getCategories: GetCategories,
    private val profileManager: ProfileManager,
) {
    /**
     * One run of the migration, which stops asking once the catalog doesn't answer.
     */
    inner class Run {
        private val failures = AtomicInteger()

        suspend fun availability(manga: Manga): List<CloudSourceAvailabilityRecord> {
            if (failures.get() >= MAX_FAILURES || !client.isEnabled()) return emptyList()
            val workId = bridge.cachedWorkIdForManga(manga) ?: return emptyList()
            val categoryIds = getCategories.await(manga.id).filterNot { it.isSystemCategory }.map { it.id }
            if (!profileManager.state.value.isMangaVisible(categoryIds)) return emptyList()

            // The request blocks its thread, so the timeout only works from outside
            val request = scope.async { runCatching { client.fetchWorkDetails(workId) }.getOrNull() }
            val details = withTimeoutOrNull(TIMEOUT) { request.await() }
            if (details == null) failures.incrementAndGet() else failures.set(0)
            return details?.sourceAvailability.orEmpty()
        }
    }

    companion object {
        private const val MAX_FAILURES = 3
        private val TIMEOUT = 2500.milliseconds
    }
}
