package mihon.feature.social

import androidx.compose.runtime.Immutable
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import logcat.LogPriority
import mihon.feature.profile.DEFAULT_PROFILE_ID
import mihon.feature.profile.ProfileManager
import mihon.sync.engine.SyncProfileScopeHolder
import mihon.sync.model.CanonicalMetadataMapper
import tachiyomi.core.common.preference.PreferenceStore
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

@Serializable
data class FollowedListBinding(
    val listId: String = "",
    val slug: String = "",
    val title: String = "",
    val categoryId: Long = 0L,
    val categoryName: String = "",
    val profileId: String = DEFAULT_PROFILE_ID,
    val ownerHandle: String = "reader",
    val visibility: String = "public",
    val followerCount: Int = 0,
    val itemCount: Int = 0,
    val isNsfw: Boolean = false,
    val lastSyncedUpdatedAtMs: Long = 0L,
)

@Serializable
data class OwnedListMetaSnapshot(
    val listId: String = "",
    val slug: String = "",
    val sourceCategoryKey: String? = null,
    val title: String = "",
    val visibility: String = "private",
    val followerCount: Int = 0,
    val itemCount: Int = 0,
    val isNsfw: Boolean = false,
)

@Immutable
data class CategoryListBadge(
    val isFollowed: Boolean,
    val isOwner: Boolean,
    val listId: String,
    val slug: String,
    val ownerHandle: String,
    val visibility: String,
    val followerCount: Int,
    val itemCount: Int,
)

@Immutable
data class SharedListMetaState(
    val followed: List<FollowedListBinding> = emptyList(),
    val owned: List<OwnedListMetaSnapshot> = emptyList(),
)

data class SyncFollowedListsResult(
    val updatedLists: Int = 0,
    val addedTitles: Int = 0,
)

sealed interface ShareCategoryResult {
    data class Success(
        val list: CloudUserListSummary,
        val shareUrl: String,
    ) : ShareCategoryResult

    data object NotSignedIn : ShareCategoryResult
    data object FeatureOff : ShareCategoryResult
    data object EmptyCategory : ShareCategoryResult
    data class Failure(val reason: String) : ShareCategoryResult
}

sealed interface ImportListResult {
    data class Success(
        val list: CloudUserListSummary,
        val categoryName: String,
        val addedCount: Int,
        val updatedCount: Int,
        val isFollowingLive: Boolean = false,
        val followerCount: Int = list.followerCount,
    ) : ImportListResult

    data class NeedsNsfwConfirmation(
        val list: CloudUserListSummary,
        val followLive: Boolean = true,
    ) : ImportListResult

    data object InvalidLink : ImportListResult
    data object NotFound : ImportListResult
    data object FeatureOff : ImportListResult
    data class Failure(val reason: String) : ImportListResult
}

data class FollowedListRefreshTarget(
    val cloudList: CloudUserListSummary,
    val existingBinding: FollowedListBinding?,
)

object SharedListMapper {
    const val HUB_ORIGIN: String = "https://komikumo.com"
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
            trimmed.startsWith("msync://", ignoreCase = true) ||
            trimmed.startsWith("komikumo://", ignoreCase = true)
        ) {
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            val querySlug = parseQueryParam(uri.rawQuery, "importList")
            if (!querySlug.isNullOrBlank()) return querySlug
            val segments = uri.rawPath.orEmpty()
                .split('/')
                .mapNotNull { decodeSegment(it).trim().takeIf { s -> s.isNotEmpty() } }
            if (uri.scheme.equals("msync", ignoreCase = true) ||
                uri.scheme.equals("komikumo", ignoreCase = true)
            ) {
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

    /**
     * Selects cloud-followed lists that need a local refresh:
     * - Already bound lists whose cloud `updatedAtMs` advanced (or `force = true`)
     * - Newly followed non-NSFW lists (e.g. followed from Web Hub) when on a standard profile
     */
    fun selectFollowedListsNeedingRefresh(
        cloudFollowing: List<CloudUserListSummary>,
        localBindings: List<FollowedListBinding>,
        activeProfileId: String,
        activeProfileIsPrivate: Boolean,
        force: Boolean = false,
    ): List<FollowedListRefreshTarget> {
        val profileBindings = localBindings.filter { it.profileId == activeProfileId }
        val byListId = profileBindings.filter { it.listId.isNotEmpty() }.associateBy { it.listId }
        val bySlug = profileBindings.filter { it.slug.isNotEmpty() }.associateBy { it.slug }

        val out = mutableListOf<FollowedListRefreshTarget>()
        for (cloudList in cloudFollowing) {
            if (cloudList.slug.isBlank()) continue
            val bound = byListId[cloudList.listId] ?: bySlug[cloudList.slug]
            if (bound != null) {
                if (force || cloudList.updatedAtMs > bound.lastSyncedUpdatedAtMs || cloudList.updatedAtMs == 0L) {
                    out += FollowedListRefreshTarget(cloudList = cloudList, existingBinding = bound)
                }
            } else if (!activeProfileIsPrivate && !cloudList.isNsfw) {
                out += FollowedListRefreshTarget(cloudList = cloudList, existingBinding = null)
            }
        }
        return out
    }

    fun buildCategoryBadgeMap(
        categories: List<Category>,
        meta: SharedListMetaState,
        activeProfileId: String,
    ): Map<Long, CategoryListBadge> {
        val result = LinkedHashMap<Long, CategoryListBadge>()
        val profilePrefix = "${normalizeKeySegment(activeProfileId).ifEmpty { DEFAULT_PROFILE_ID }}:"

        val ownedByKey = meta.owned
            .filter { !it.sourceCategoryKey.isNullOrBlank() }
            .associateBy { it.sourceCategoryKey!!.lowercase() }
        val ownedByTitle = meta.owned
            .filter { it.sourceCategoryKey.isNullOrBlank() || it.sourceCategoryKey.startsWith(profilePrefix) }
            .associateBy { it.title.trim().lowercase() }

        val followedForProfile = meta.followed.filter { it.profileId == activeProfileId }
        val followedByCatId = followedForProfile.filter { it.categoryId > 0L }.associateBy { it.categoryId }
        val followedByName = followedForProfile.associateBy { it.categoryName.trim().lowercase() }

        for (category in categories) {
            val followed = followedByCatId[category.id]
                ?: followedByName[category.name.trim().lowercase()]
            if (followed != null) {
                result[category.id] = CategoryListBadge(
                    isFollowed = true,
                    isOwner = false,
                    listId = followed.listId,
                    slug = followed.slug,
                    ownerHandle = followed.ownerHandle,
                    visibility = followed.visibility,
                    followerCount = followed.followerCount.coerceAtLeast(0),
                    itemCount = followed.itemCount.coerceAtLeast(0),
                )
                continue
            }

            val expectedKey = buildSourceCategoryKey(activeProfileId, category.name).lowercase()
            val owned = ownedByKey[expectedKey] ?: ownedByTitle[category.name.trim().lowercase()]
            if (owned != null) {
                result[category.id] = CategoryListBadge(
                    isFollowed = false,
                    isOwner = true,
                    listId = owned.listId,
                    slug = owned.slug,
                    ownerHandle = "",
                    visibility = owned.visibility,
                    followerCount = owned.followerCount.coerceAtLeast(0),
                    itemCount = owned.itemCount.coerceAtLeast(0),
                )
            }
        }
        return result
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
    private val preferenceStore: PreferenceStore,
) {
    private val isSyncingStandard = AtomicBoolean(false)
    private val isSyncingFollowed = AtomicBoolean(false)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val followedPref = preferenceStore.getString(PREF_FOLLOWED_LISTS_JSON, "[]")
    private val ownedPref = preferenceStore.getString(PREF_OWNED_LISTS_JSON, "[]")

    private val _listMetaState = MutableStateFlow(
        SharedListMetaState(
            followed = decodeFollowed(followedPref.get()),
            owned = decodeOwned(ownedPref.get()),
        ),
    )
    val listMetaState: StateFlow<SharedListMetaState> = _listMetaState.asStateFlow()

    fun hasGlcAccount(): Boolean = msyncCloudClient.hasAuthToken()

    /** Lists use the same server as Smart Library Normalization, so they are off while it is off. */
    fun isFeatureEnabled(): Boolean = msyncCloudClient.isEnabled()

    suspend fun syncStandardCategoriesBestEffort() {
        if (!msyncCloudClient.isEnabled() || !msyncCloudClient.hasAuthToken()) return
        val profileState = profileManager.state.value
        val activeProfile = profileState.activeProfile
        if (!activeProfile.allowsCommunityCatalog) return
        if (!isSyncingStandard.compareAndSet(false, true)) return

        try {
            withContext(Dispatchers.IO) {
                val followedCategoryIds = _listMetaState.value.followed
                    .filter { it.profileId == activeProfile.profileId }
                    .mapTo(HashSet()) { it.categoryId }
                val categories = categoryRepository.getAll()
                    .filterNot(Category::isSystemCategory)
                    .filter { profileState.isCategoryVisible(it.id) }
                    .filterNot { it.id in followedCategoryIds }
                if (categories.isNotEmpty()) {
                    val library = mangaRepository.getLibraryManga()
                        .filter { profileState.isMangaVisible(it.categories) }
                        .filter { CatalogContributionMapper.isPublicIndexableManga(it.manga, activeProfile) }
                    if (library.isNotEmpty()) {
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
                            val synced = msyncCloudClient.syncCategoryLists(inputs)
                            if (!synced.isNullOrEmpty()) {
                                mergeOwnedMetaCache(synced)
                            }
                        }
                    }
                }
            }
            syncFollowedListsBestEffort(force = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Best-effort category list sync skipped" }
        } finally {
            isSyncingStandard.set(false)
        }
    }

    suspend fun syncFollowedListsBestEffort(force: Boolean = false): SyncFollowedListsResult {
        if (!msyncCloudClient.isEnabled() || !msyncCloudClient.hasAuthToken()) return SyncFollowedListsResult()
        if (!isSyncingFollowed.compareAndSet(false, true)) return SyncFollowedListsResult()

        var updatedLists = 0
        var addedTitles = 0
        return try {
            withContext(Dispatchers.IO) {
                val myLists = msyncCloudClient.fetchMyLists() ?: return@withContext SyncFollowedListsResult()
                replaceOwnedMetaCache(myLists.owned)

                val profileState = profileManager.state.value
                val activeProfile = profileState.activeProfile
                val activeProfileIsPrivate = !activeProfile.allowsCommunityCatalog

                val cloudFollowById = myLists.following.associateBy { it.listId }
                val cloudFollowBySlug = myLists.following.associateBy { it.slug }

                var currentFollowed = _listMetaState.value.followed
                var bindingsChanged = false
                val updatedBindings = mutableListOf<FollowedListBinding>()
                for (binding in currentFollowed) {
                    if (binding.profileId != activeProfile.profileId) {
                        updatedBindings += binding
                        continue
                    }
                    val live = cloudFollowById[binding.listId] ?: cloudFollowBySlug[binding.slug]
                    if (live == null) {
                        // User unfollowed this list from Web Hub or another device; keep local category intact.
                        bindingsChanged = true
                        continue
                    }
                    val refreshed = binding.copy(
                        listId = live.listId.ifEmpty { binding.listId },
                        slug = live.slug.ifEmpty { binding.slug },
                        ownerHandle = live.ownerHandle.ifEmpty { binding.ownerHandle },
                        visibility = live.visibility.ifEmpty { binding.visibility },
                        followerCount = live.followerCount.coerceAtLeast(0),
                        itemCount = live.itemCount.coerceAtLeast(0),
                    )
                    if (refreshed != binding) bindingsChanged = true
                    updatedBindings += refreshed
                }
                if (bindingsChanged) {
                    currentFollowed = updatedBindings
                    saveFollowedBindings(currentFollowed)
                }

                val targets = SharedListMapper.selectFollowedListsNeedingRefresh(
                    cloudFollowing = myLists.following,
                    localBindings = currentFollowed,
                    activeProfileId = activeProfile.profileId,
                    activeProfileIsPrivate = activeProfileIsPrivate,
                    force = force,
                )

                for (target in targets) {
                    val detail = msyncCloudClient.fetchUserList(target.cloudList.slug) ?: continue
                    val desiredName = target.existingBinding?.categoryName?.takeIf { it.isNotBlank() }
                        ?: detail.list.title
                    val category = resolveOrCreateTargetCategory(
                        existingCategoryId = target.existingBinding?.categoryId,
                        desiredName = desiredName,
                        activeProfileId = activeProfile.profileId,
                    ) ?: continue

                    val (added, _) = mergeItemsIntoCategory(detail, category)
                    addedTitles += added
                    updatedLists += 1

                    val nextBinding = FollowedListBinding(
                        listId = detail.list.listId,
                        slug = detail.list.slug,
                        title = detail.list.title,
                        categoryId = category.id,
                        categoryName = category.name,
                        profileId = activeProfile.profileId,
                        ownerHandle = detail.list.ownerHandle,
                        visibility = detail.list.visibility,
                        followerCount = detail.list.followerCount.coerceAtLeast(0),
                        itemCount = detail.list.itemCount.coerceAtLeast(0),
                        isNsfw = detail.list.isNsfw,
                        lastSyncedUpdatedAtMs = detail.list.updatedAtMs,
                    )
                    currentFollowed = upsertFollowedBinding(currentFollowed, nextBinding)
                    saveFollowedBindings(currentFollowed)
                }

                if (addedTitles > 0) {
                    syncProfileScopeHolder.notifyChanged()
                }
                SyncFollowedListsResult(updatedLists = updatedLists, addedTitles = addedTitles)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Followed list sync skipped" }
            SyncFollowedListsResult(updatedLists = updatedLists, addedTitles = addedTitles)
        } finally {
            isSyncingFollowed.set(false)
        }
    }

    suspend fun unfollowCategoryList(categoryId: Long): Boolean {
        val activeProfileId = profileManager.state.value.activeProfileId
        val binding = _listMetaState.value.followed.firstOrNull {
            it.profileId == activeProfileId && it.categoryId == categoryId
        } ?: return false

        return try {
            withContext(Dispatchers.IO) {
                val slugOrId = binding.slug.ifEmpty { binding.listId }
                if (msyncCloudClient.hasAuthToken() && slugOrId.isNotEmpty()) {
                    val resp = msyncCloudClient.toggleFollowList(slugOrId)
                    if (resp != null && resp.following) {
                        // Endpoint is a toggle; if stale state flipped it on, toggle back off.
                        msyncCloudClient.toggleFollowList(slugOrId)
                    }
                }
                val remaining = _listMetaState.value.followed.filterNot {
                    it.profileId == activeProfileId && it.categoryId == categoryId
                }
                saveFollowedBindings(remaining)
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Failed to unfollow list on cloud; unbinding locally" }
            val remaining = _listMetaState.value.followed.filterNot {
                it.profileId == activeProfileId && it.categoryId == categoryId
            }
            saveFollowedBindings(remaining)
            true
        }
    }

    suspend fun shareCategory(
        category: Category,
        visibility: String,
        includePrivateProfile: Boolean = false,
        isNsfwOverride: Boolean? = null,
        description: String? = null,
    ): ShareCategoryResult {
        if (!msyncCloudClient.isEnabled()) return ShareCategoryResult.FeatureOff
        if (!msyncCloudClient.hasAuthToken()) return ShareCategoryResult.NotSignedIn
        val profileState = profileManager.state.value
        val activeProfile = profileState.activeProfile
        val isPrivProfile = !activeProfile.allowsCommunityCatalog
        if (isPrivProfile && !includePrivateProfile) {
            return ShareCategoryResult.Failure("Hidden, locked or NSFW profile requires explicit confirmation.")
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
                    ?: return@withContext ShareCategoryResult.Failure("Failed to publish list to Komikumo Cloud.")

                mergeOwnedMetaCache(listOf(synced))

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
        followLive: Boolean = true,
    ): ImportListResult {
        val slug = SharedListMapper.parseListSlug(rawSlugOrUrl) ?: return ImportListResult.InvalidLink
        if (!msyncCloudClient.isEnabled()) return ImportListResult.FeatureOff
        return try {
            withContext(Dispatchers.IO) {
                val detail = msyncCloudClient.fetchUserList(slug)
                    ?: return@withContext ImportListResult.NotFound
                if (detail.list.isNsfw && !confirmNsfw) {
                    return@withContext ImportListResult.NeedsNsfwConfirmation(
                        list = detail.list,
                        followLive = followLive,
                    )
                }

                val profileState = profileManager.state.value
                val activeProfile = profileState.activeProfile
                val targetCategory = ensureCategoryInActiveProfile(detail.list.title, activeProfile.profileId)
                    ?: return@withContext ImportListResult.Failure("Could not create category for list.")

                val (addedCount, updatedCount) = mergeItemsIntoCategory(detail, targetCategory)

                var isFollowingLive = false
                var followerCount = detail.list.followerCount.coerceAtLeast(0)
                if (followLive && msyncCloudClient.hasAuthToken() && !detail.list.isOwner) {
                    if (detail.list.isFollowing) {
                        isFollowingLive = true
                    } else {
                        val followResp = msyncCloudClient.toggleFollowList(detail.list.slug.ifEmpty { slug })
                        if (followResp != null && followResp.following) {
                            isFollowingLive = true
                            followerCount = followResp.followerCount.coerceAtLeast(0)
                        }
                    }
                    if (isFollowingLive) {
                        val binding = FollowedListBinding(
                            listId = detail.list.listId,
                            slug = detail.list.slug,
                            title = detail.list.title,
                            categoryId = targetCategory.id,
                            categoryName = targetCategory.name,
                            profileId = activeProfile.profileId,
                            ownerHandle = detail.list.ownerHandle,
                            visibility = detail.list.visibility,
                            followerCount = followerCount,
                            itemCount = detail.list.itemCount.coerceAtLeast(detail.items.size),
                            isNsfw = detail.list.isNsfw,
                            lastSyncedUpdatedAtMs = detail.list.updatedAtMs,
                        )
                        saveFollowedBindings(upsertFollowedBinding(_listMetaState.value.followed, binding))
                    }
                }

                syncProfileScopeHolder.notifyChanged()
                ImportListResult.Success(
                    list = detail.list.copy(followerCount = followerCount, isFollowing = isFollowingLive),
                    categoryName = targetCategory.name,
                    addedCount = addedCount,
                    updatedCount = updatedCount,
                    isFollowingLive = isFollowingLive,
                    followerCount = followerCount,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ImportListResult.Failure(e.message ?: e::class.simpleName ?: "Unknown error")
        }
    }

    private suspend fun mergeItemsIntoCategory(
        detail: CloudUserListDetailResponse,
        targetCategory: Category,
    ): Pair<Int, Int> {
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

        return addedCount to updatedCount
    }

    private suspend fun resolveOrCreateTargetCategory(
        existingCategoryId: Long?,
        desiredName: String,
        activeProfileId: String,
    ): Category? {
        if (existingCategoryId != null && existingCategoryId > 0L) {
            val found = categoryRepository.getAll().firstOrNull { it.id == existingCategoryId && !it.isSystemCategory }
            if (found != null) return found
        }
        return ensureCategoryInActiveProfile(desiredName, activeProfileId)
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

    private fun upsertFollowedBinding(
        current: List<FollowedListBinding>,
        incoming: FollowedListBinding,
    ): List<FollowedListBinding> {
        val next = current.toMutableList()
        val idx = next.indexOfFirst {
            it.profileId == incoming.profileId &&
                (
                    (incoming.listId.isNotEmpty() && it.listId == incoming.listId) ||
                        (incoming.slug.isNotEmpty() && it.slug == incoming.slug) ||
                        (incoming.categoryId > 0L && it.categoryId == incoming.categoryId)
                    )
        }
        if (idx >= 0) {
            next[idx] = incoming
        } else {
            next += incoming
        }
        return next
    }

    private fun saveFollowedBindings(bindings: List<FollowedListBinding>) {
        runCatching {
            followedPref.set(json.encodeToString(ListSerializer(FollowedListBinding.serializer()), bindings))
        }
        _listMetaState.value = _listMetaState.value.copy(followed = bindings)
    }

    private fun replaceOwnedMetaCache(owned: List<CloudUserListSummary>) {
        val snapshots = owned.map { it.toOwnedSnapshot() }
        runCatching {
            ownedPref.set(json.encodeToString(ListSerializer(OwnedListMetaSnapshot.serializer()), snapshots))
        }
        _listMetaState.value = _listMetaState.value.copy(owned = snapshots)
    }

    private fun mergeOwnedMetaCache(synced: List<CloudUserListSummary>) {
        val merged = LinkedHashMap<String, OwnedListMetaSnapshot>()
        for (existing in _listMetaState.value.owned) {
            if (existing.listId.isNotEmpty()) merged[existing.listId] = existing
        }
        for (item in synced) {
            if (item.listId.isNotEmpty()) merged[item.listId] = item.toOwnedSnapshot()
        }
        val next = merged.values.toList()
        runCatching {
            ownedPref.set(json.encodeToString(ListSerializer(OwnedListMetaSnapshot.serializer()), next))
        }
        _listMetaState.value = _listMetaState.value.copy(owned = next)
    }

    private fun CloudUserListSummary.toOwnedSnapshot(): OwnedListMetaSnapshot {
        return OwnedListMetaSnapshot(
            listId = listId,
            slug = slug,
            sourceCategoryKey = sourceCategoryKey,
            title = title,
            visibility = visibility,
            followerCount = followerCount.coerceAtLeast(0),
            itemCount = itemCount.coerceAtLeast(0),
            isNsfw = isNsfw,
        )
    }

    private fun decodeFollowed(raw: String): List<FollowedListBinding> {
        return runCatching {
            json.decodeFromString(ListSerializer(FollowedListBinding.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    private fun decodeOwned(raw: String): List<OwnedListMetaSnapshot> {
        return runCatching {
            json.decodeFromString(ListSerializer(OwnedListMetaSnapshot.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    companion object {
        private const val PREF_FOLLOWED_LISTS_JSON = "msync_followed_lists_v1"
        private const val PREF_OWNED_LISTS_JSON = "msync_owned_lists_meta_v1"
    }
}
