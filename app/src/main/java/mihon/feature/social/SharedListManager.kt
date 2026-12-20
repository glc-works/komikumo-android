package mihon.feature.social

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.feature.profile.DEFAULT_PROFILE_ID
import mihon.feature.profile.ProfileManager
import mihon.sync.engine.SyncProfileScopeHolder
import mihon.sync.model.CanonicalMetadataMapper
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaStatus
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.track.repository.TrackRepository
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Clock
import kotlin.time.Instant

sealed interface ShareCategoryResult {
    data class Success(
        val list: CloudUserListSummary,
        val shareUrl: String,
    ) : ShareCategoryResult

    data object NotSignedIn : ShareCategoryResult
    data object EmptyCategory : ShareCategoryResult
    data class Failure(val reason: String) : ShareCategoryResult
}

sealed interface ImportListResult {
    data class Success(
        val list: CloudUserListSummary,
        val categoryName: String,
        val addedCount: Int,
        val updatedCount: Int,
    ) : ImportListResult

    data class NeedsNsfwConfirmation(val list: CloudUserListSummary) : ImportListResult
    data object InvalidLink : ImportListResult
    data object NotFound : ImportListResult
    data class Failure(val reason: String) : ImportListResult
}

object SharedListMapper {
    const val HUB_ORIGIN: String = "https://msync.glcode.id"
    private val NON_ALNUM_REGEX = Regex("[^a-z0-9\\p{L}]+")
    private val BARE_SLUG_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9_-]{1,100}$")

    fun normalizeKeySegment(raw: String): String {
        return raw.trim()
            .lowercase()
            .replace(NON_ALNUM_REGEX, "-")
            .trim('-')
            .take(80)
    }

    fun normalizeTitleKey(raw: String): String {
        return raw.trim()
            .lowercase()
            .replace(NON_ALNUM_REGEX, " ")
            .trim()
    }

    fun buildSourceCategoryKey(profileId: String, categoryName: String): String {
        val prof = normalizeKeySegment(profileId).ifEmpty { DEFAULT_PROFILE_ID }
        val cat = normalizeKeySegment(categoryName).ifEmpty { "category" }
        return "$prof:$cat".take(160)
    }

    fun buildShareUrl(slug: String): String = "$HUB_ORIGIN/l/$slug"

    fun parseListSlug(rawInput: String?): String? {
        val trimmed = rawInput?.trim().orEmpty()
        if (trimmed.isEmpty()) return null

        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("msync://", ignoreCase = true)
        ) {
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            val querySlug = parseQueryParam(uri.rawQuery, "importList")
            if (!querySlug.isNullOrBlank()) return querySlug
            val segments = uri.rawPath.orEmpty()
                .split('/')
                .mapNotNull { decodeSegment(it).trim().takeIf { s -> s.isNotEmpty() } }
            if (uri.scheme.equals("msync", ignoreCase = true)) {
                val host = uri.host?.lowercase().orEmpty()
                return when (host) {
                    "l", "list", "lists" -> segments.firstOrNull()
                    else -> null
                }
            }
            val first = segments.firstOrNull()?.lowercase().orEmpty()
            return if (first in setOf("l", "list", "lists")) segments.getOrNull(1) else null
        }

        val cleanedPath = trimmed.trimEnd('/')
        val pathSegments = cleanedPath.split('/').filter { it.isNotBlank() }
        if (pathSegments.size == 2 && pathSegments[0].lowercase() in setOf("l", "list", "lists")) {
            return decodeSegment(pathSegments[1]).takeIf { it.isNotBlank() }
        }
        return trimmed.takeIf { BARE_SLUG_REGEX.matches(it) }
    }

    fun mapCloudStatus(rawStatus: String?): MangaStatus {
        return when (rawStatus?.trim()?.lowercase()) {
            "ongoing", "publishing", "releasing" -> MangaStatus.Ongoing
            "completed", "finished", "complete" -> MangaStatus.Completed
            "hiatus", "on hiatus" -> MangaStatus.OnHiatus
            "cancelled", "canceled" -> MangaStatus.Cancelled
            "dropped" -> MangaStatus.Dropped
            else -> MangaStatus.Unknown
        }
    }

    fun buildCatalogManga(
        work: CloudWorkSummary,
        resolvedCoverUrl: String?,
        now: Instant,
    ): Manga {
        return Manga.create().copy(
            source = MsyncCatalogSource.ID,
            url = "/work/${work.workId}",
            title = work.canonicalTitle.trim(),
            author = work.author?.trim()?.takeIf { it.isNotEmpty() },
            description = work.synopsis?.trim()?.takeIf { it.isNotEmpty() },
            genre = work.tags.takeIf { it.isNotEmpty() },
            status = mapCloudStatus(work.status),
            thumbnailUrl = resolvedCoverUrl,
            favoriteAt = now,
            initialized = true,
            lastUpdate = now,
        )
    }

    private fun decodeSegment(raw: String): String {
        return runCatching { URLDecoder.decode(raw, StandardCharsets.UTF_8.name()) }.getOrDefault(raw)
    }

    private fun parseQueryParam(rawQuery: String?, key: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        for (pair in rawQuery.split('&')) {
            val idx = pair.indexOf('=')
            val k = if (idx >= 0) decodeSegment(pair.substring(0, idx)) else decodeSegment(pair)
            if (k.equals(key, ignoreCase = true) && idx >= 0) {
                return decodeSegment(pair.substring(idx + 1)).trim()
            }
        }
        return null
    }
}

@Inject
@SingleIn(AppScope::class)
class SharedListManager(
    private val msyncCloudClient: MsyncCloudClient,
    private val mangaRepository: MangaRepository,
    private val categoryRepository: CategoryRepository,
    private val trackRepository: TrackRepository,
    private val createCategoryWithName: CreateCategoryWithName,
    private val setMangaCategories: SetMangaCategories,
    private val profileManager: ProfileManager,
    private val syncProfileScopeHolder: SyncProfileScopeHolder,
) {
    private val isSyncingStandard = AtomicBoolean(false)

    suspend fun syncStandardCategoriesBestEffort() {
        if (!msyncCloudClient.isEnabled() || !msyncCloudClient.hasAuthToken()) return
        val profileState = profileManager.state.value
        val activeProfile = profileState.activeProfile
        if (activeProfile.isHidden || activeProfile.isNsfwVault) return
        if (!isSyncingStandard.compareAndSet(false, true)) return

        try {
            withContext(Dispatchers.IO) {
                val categories = categoryRepository.getAll()
                    .filterNot(Category::isSystemCategory)
                    .filter { profileState.isCategoryVisible(it.id) }
                if (categories.isEmpty()) return@withContext

                val library = mangaRepository.getLibraryManga()
                    .filter { profileState.isMangaVisible(it.categories) }
                    .filter { CatalogContributionMapper.isPublicIndexableManga(it.manga, activeProfile) }
                if (library.isEmpty()) return@withContext

                val workIdByMangaId = resolveWorkIdsForMangas(library.map { it.manga })
                val inputs = categories.mapNotNull { category ->
                    val workIds = library
                        .filter { category.id in it.categories }
                        .mapNotNull { workIdByMangaId[it.id] }
                        .distinct()
                    if (workIds.isEmpty()) return@mapNotNull null
                    CloudSyncCategoryListInput(
                        sourceCategoryKey = SharedListMapper.buildSourceCategoryKey(
                            activeProfile.profileId,
                            category.name,
                        ),
                        title = category.name,
                        workIds = workIds,
                    )
                }
                if (inputs.isNotEmpty()) {
                    msyncCloudClient.syncCategoryLists(inputs)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Best-effort category list sync skipped" }
        } finally {
            isSyncingStandard.set(false)
        }
    }

    suspend fun shareCategory(
        category: Category,
        visibility: String,
        includePrivateProfile: Boolean = false,
        isNsfwOverride: Boolean? = null,
        description: String? = null,
    ): ShareCategoryResult {
        if (!msyncCloudClient.hasAuthToken()) return ShareCategoryResult.NotSignedIn
        val profileState = profileManager.state.value
        val activeProfile = profileState.activeProfile
        val isPrivProfile = activeProfile.isHidden || activeProfile.isNsfwVault
        if (isPrivProfile && !includePrivateProfile) {
            return ShareCategoryResult.Failure("Hidden/NSFW profile requires explicit confirmation.")
        }

        return try {
            withContext(Dispatchers.IO) {
                val inCategory = mangaRepository.getLibraryManga()
                    .filter { category.id in it.categories && profileState.isMangaVisible(it.categories) }
                    .map { it.manga }
                if (inCategory.isEmpty()) return@withContext ShareCategoryResult.EmptyCategory

                val workIds = resolveWorkIdsForMangas(inCategory).values.distinct()
                if (workIds.isEmpty()) return@withContext ShareCategoryResult.EmptyCategory

                val cleanVisibility = when (visibility.lowercase()) {
                    "public", "unlisted", "private" -> visibility.lowercase()
                    else -> "unlisted"
                }
                val resolvedNsfw = isNsfwOverride ?: isPrivProfile
                val input = CloudSyncCategoryListInput(
                    sourceCategoryKey = SharedListMapper.buildSourceCategoryKey(
                        activeProfile.profileId,
                        category.name,
                    ),
                    title = category.name,
                    workIds = workIds,
                    isNsfw = resolvedNsfw,
                    visibility = cleanVisibility,
                    description = description?.trim(),
                )
                val synced = msyncCloudClient.syncCategoryLists(listOf(input))
                    ?.firstOrNull()
                    ?: return@withContext ShareCategoryResult.Failure("Failed to publish list to MSync Cloud.")

                ShareCategoryResult.Success(
                    list = synced,
                    shareUrl = SharedListMapper.buildShareUrl(synced.slug),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ShareCategoryResult.Failure(e.message ?: e::class.simpleName ?: "Unknown error")
        }
    }

    suspend fun importSharedList(
        rawSlugOrUrl: String,
        confirmNsfw: Boolean = false,
    ): ImportListResult {
        val slug = SharedListMapper.parseListSlug(rawSlugOrUrl) ?: return ImportListResult.InvalidLink
        return try {
            withContext(Dispatchers.IO) {
                val detail = msyncCloudClient.fetchUserList(slug)
                    ?: return@withContext ImportListResult.NotFound
                if (detail.list.isNsfw && !confirmNsfw) {
                    return@withContext ImportListResult.NeedsNsfwConfirmation(detail.list)
                }

                val profileState = profileManager.state.value
                val activeProfile = profileState.activeProfile
                val targetCategory = ensureCategoryInActiveProfile(detail.list.title, activeProfile.profileId)
                    ?: return@withContext ImportListResult.Failure("Could not create category for list.")

                val existingLibrary = mangaRepository.getLibraryManga()
                val existingByTitle = existingLibrary.associateBy {
                    SharedListMapper.normalizeTitleKey(it.manga.title)
                }
                val now = Clock.System.now()

                var addedCount = 0
                var updatedCount = 0

                for (item in detail.items) {
                    val work = item.work
                    val existing = existingByTitle[SharedListMapper.normalizeTitleKey(work.canonicalTitle)]
                    if (existing != null) {
                        if (targetCategory.id !in existing.categories) {
                            val nextCategories = (existing.categories + targetCategory.id).distinct()
                            setMangaCategories.await(existing.id, nextCategories)
                            updatedCount += 1
                        }
                        continue
                    }

                    val catalogUrl = "/work/${work.workId}"
                    val existingCatalog = mangaRepository.getMangaByUrlAndSourceId(
                        url = catalogUrl,
                        sourceId = MsyncCatalogSource.ID,
                    )
                    val targetMangaId = if (existingCatalog != null) {
                        if (!existingCatalog.favorite) {
                            mangaRepository.update(
                                MangaUpdate(existingCatalog.id) {
                                    favoriteAt = now
                                },
                            )
                        }
                        existingCatalog.id
                    } else {
                        val coverUrl = msyncCloudClient.resolveCoverUrl(work.coverUrl)
                        val newManga = SharedListMapper.buildCatalogManga(work, coverUrl, now)
                        mangaRepository.insertNetworkManga(listOf(newManga)).firstOrNull()?.id
                    } ?: continue

                    val currentCatIds = categoryRepository.getCategoriesByMangaId(targetMangaId)
                        .map { it.id }
                    val nextCatIds = (currentCatIds + targetCategory.id).distinct()
                    setMangaCategories.await(targetMangaId, nextCatIds)
                    addedCount += 1
                }

                syncProfileScopeHolder.notifyChanged()
                ImportListResult.Success(
                    list = detail.list,
                    categoryName = targetCategory.name,
                    addedCount = addedCount,
                    updatedCount = updatedCount,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ImportListResult.Failure(e.message ?: e::class.simpleName ?: "Unknown error")
        }
    }

    private suspend fun ensureCategoryInActiveProfile(
        rawTitle: String,
        activeProfileId: String,
    ): Category? {
        val cleanName = rawTitle.trim().take(60).ifEmpty { "Shared List" }
        val existing = categoryRepository.getAll()
            .filterNot(Category::isSystemCategory)
            .firstOrNull { it.name.equals(cleanName, ignoreCase = true) }
        if (existing != null) {
            if (activeProfileId != DEFAULT_PROFILE_ID) {
                profileManager.attachCategoriesToProfile(activeProfileId, setOf(existing.id))
            }
            return existing
        }

        val beforeIds = categoryRepository.getAll().mapTo(HashSet()) { it.id }
        createCategoryWithName.await(cleanName)
        val after = categoryRepository.getAll()
        val created = after.firstOrNull { it.id !in beforeIds && !it.isSystemCategory }
            ?: after.lastOrNull { it.name.equals(cleanName, ignoreCase = true) && !it.isSystemCategory }
        if (created != null && activeProfileId != DEFAULT_PROFILE_ID) {
            profileManager.attachCategoriesToProfile(activeProfileId, setOf(created.id))
        }
        return created
    }

    private suspend fun resolveWorkIdsForMangas(mangas: List<Manga>): Map<Long, String> {
        val result = LinkedHashMap<Long, String>()
        val needLookup = mutableListOf<Manga>()

        for (manga in mangas) {
            if (manga.source == MsyncCatalogSource.ID && manga.url.startsWith("/work/")) {
                val wid = manga.url.removePrefix("/work/").trim()
                if (wid.isNotEmpty()) {
                    result[manga.id] = wid
                    continue
                }
            }
            needLookup += manga
        }

        if (needLookup.isEmpty()) return result

        val tracksByMangaId = needLookup.associate { manga ->
            manga.id to trackRepository.getTracksByMangaId(manga.id)
        }

        // First try fast catalog-check batch to get existing canonical workIds without creating duplicates
        for (chunk in needLookup.chunked(100)) {
            val checkItems = chunk.mapNotNull { manga ->
                val tracks = tracksByMangaId[manga.id].orEmpty()
                val fp = CanonicalMetadataMapper.buildFingerprint(manga, tracks) ?: return@mapNotNull null
                CloudCatalogCheckItem(
                    key = manga.id.toString(),
                    normalizedTitle = fp.normalizedTitle,
                    normalizedAuthor = fp.normalizedAuthor,
                    externalIds = fp.externalIds,
                )
            }
            if (checkItems.isEmpty()) continue
            val checked = msyncCloudClient.checkCatalog(checkItems)?.results.orEmpty()
            for (r in checked) {
                val mid = r.key.toLongOrNull() ?: continue
                val wid = r.work?.workId?.takeIf { it.isNotBlank() } ?: continue
                result[mid] = wid
            }
        }

        // For any remaining titles not yet in catalog, resolve via /v1/works/resolve (capped for responsiveness)
        for (manga in needLookup.filter { it.id !in result }.take(40)) {
            val tracks = tracksByMangaId[manga.id].orEmpty()
            val fp = CanonicalMetadataMapper.buildFingerprint(manga, tracks) ?: continue
            val resolved = msyncCloudClient.resolveWork(
                title = manga.title,
                author = manga.author,
                fingerprint = fp,
                synopsis = manga.description?.trim()?.take(2000),
                status = CatalogContributionMapper.mapMangaStatus(manga.status.code.toLong()),
                coverUrl = CatalogContributionMapper.safeHttpsCoverUrl(manga.thumbnailUrl),
            )
            if (resolved != null && resolved.workId.isNotBlank()) {
                result[manga.id] = resolved.workId
            }
        }

        return result
    }
}
