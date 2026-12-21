package mihon.feature.social

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import mihon.sync.auth.GlcOidcAuthClient
import mihon.sync.config.SyncCredentialStore
import mihon.sync.config.SyncPreferences
import mihon.sync.di.SyncHttpClient
import mihon.sync.model.CanonicalWorkFingerprint
import mihon.sync.model.WireExternalIds
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder

enum class CloudCommentSort(val queryValue: String) {
    NEW("new"),
    TOP("top"),
}

@Serializable
data class CloudWorkResolveRequest(
    val title: String,
    val author: String? = null,
    val fingerprint: CanonicalWorkFingerprint,
    val synopsis: String? = null,
    val status: String? = null,
    val coverUrl: String? = null,
)

@Serializable
data class CloudChapterMetadataInput(
    val chapterNumber: Double,
    val volumeNumber: Double? = null,
    val chapterTitle: String? = null,
    val publishedAtMs: Long? = null,
)

@Serializable
data class CloudSyncChaptersRequest(
    val chapters: List<CloudChapterMetadataInput>,
)

@Serializable
data class CloudSyncChaptersResponse(
    val workId: String,
    val syncedCount: Int = 0,
    val totalChapters: Int = 0,
)

@Serializable
data class CloudTrackerListing(
    val tracker: String,
    val remoteId: String,
    val listedTitle: String,
    val url: String? = null,
)

@Serializable
data class CloudSourceAvailabilitySignal(
    val sourceKey: String,
    val lang: String? = null,
    val latestChapter: Double? = null,
)

@Serializable
data class CloudSourceAvailabilityRecord(
    val sourceKey: String,
    val lang: String = "",
    val latestChapter: Double? = null,
    val reportCount: Int = 1,
    val updatedAtMs: Long = 0L,
)

@Serializable
data class CloudWorkDetailsResponse(
    val workId: String,
    val sourceAvailability: List<CloudSourceAvailabilityRecord> = emptyList(),
    val similarWorks: List<CloudWorkSummary> = emptyList(),
    // msync-cloud serializes scoreDistribution as a 5-element array [1-star..5-star].
    val scoreDistribution: List<Int> = emptyList(),
)

@Serializable
data class CloudGenreCount(
    val tag: String,
    val count: Int = 0,
)

@Serializable
data class CloudGenreListResponse(
    val genres: List<CloudGenreCount> = emptyList(),
)

@Serializable
data class CloudRankedWorkEntry(
    val rank: Int,
    val work: CloudWorkSummary,
    val readerCount: Int = 0,
    val sourceCount: Int = 0,
)

@Serializable
data class CloudRankingsResponse(
    val genre: String? = null,
    val subgenre: String? = null,
    val format: String? = null,
    val rankings: List<CloudRankedWorkEntry> = emptyList(),
)

@Serializable
data class CloudUserLibraryEntry(
    val work: CloudWorkSummary,
    val status: String,
    val progressChapter: Double? = null,
    val isFavorite: Boolean = false,
    val updatedAtMs: Long = 0L,
)

@Serializable
data class CloudUserLibraryResponse(
    val entries: List<CloudUserLibraryEntry> = emptyList(),
)

@Serializable
data class CloudUpsertUserLibraryRequest(
    val status: String? = null,
    val progressChapter: Double? = null,
    val isFavorite: Boolean? = null,
)

@Serializable
data class CloudUserListSummary(
    val listId: String,
    val slug: String,
    val ownerHandle: String,
    val title: String,
    val description: String = "",
    val visibility: String,
    val isNsfw: Boolean = false,
    val sourceCategoryKey: String? = null,
    val itemCount: Int = 0,
    val followerCount: Int = 0,
    val previewCovers: List<String> = emptyList(),
    val isOwner: Boolean = false,
    val isFollowing: Boolean = false,
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
)

@Serializable
data class CloudUserListItem(
    val work: CloudWorkSummary,
    val position: Int = 0,
    val note: String = "",
    val addedAtMs: Long = 0L,
)

@Serializable
data class CloudUserListDetailResponse(
    val list: CloudUserListSummary,
    val items: List<CloudUserListItem> = emptyList(),
)

@Serializable
data class CloudMyListsResponse(
    val owned: List<CloudUserListSummary> = emptyList(),
    val following: List<CloudUserListSummary> = emptyList(),
)

@Serializable
data class CloudSyncCategoryListInput(
    val sourceCategoryKey: String,
    val title: String,
    val workIds: List<String> = emptyList(),
    val isNsfw: Boolean? = null,
    val visibility: String? = null,
    val description: String? = null,
)

@Serializable
data class CloudSyncCategoriesRequest(
    val categories: List<CloudSyncCategoryListInput>,
)

@Serializable
data class CloudSyncCategoriesResponse(
    val lists: List<CloudUserListSummary> = emptyList(),
)

@Serializable
data class CloudUpdateUserListRequest(
    val title: String? = null,
    val description: String? = null,
    val visibility: String? = null,
    val isNsfw: Boolean? = null,
)

@Serializable
data class CloudFollowListResponse(
    val listId: String = "",
    val following: Boolean = false,
    val followerCount: Int = 0,
)

@Serializable
data class CloudCatalogCheckItem(
    val key: String,
    val normalizedTitle: String,
    val normalizedAuthor: String? = null,
    val externalIds: WireExternalIds? = null,
    val localMaxChapter: Double? = null,
    val localChapterCount: Int? = null,
)

@Serializable
data class CloudCatalogCheckRequest(
    val items: List<CloudCatalogCheckItem>,
)

@Serializable
data class CloudCatalogCheckResult(
    val key: String,
    val exists: Boolean,
    val needsMetadata: Boolean = false,
    val needsChapters: Boolean = false,
    val serverLatestChapter: Double? = null,
    val serverChapterCount: Int = 0,
    val aliases: List<String> = emptyList(),
    val work: CloudWorkSummary? = null,
)

@Serializable
data class CloudCatalogCheckResponse(
    val results: List<CloudCatalogCheckResult> = emptyList(),
)

@Serializable
data class CloudBatchContributeItem(
    val title: String,
    val author: String? = null,
    val fingerprint: CanonicalWorkFingerprint,
    val synopsis: String? = null,
    val status: String? = null,
    val coverUrl: String? = null,
    val chapters: List<CloudChapterMetadataInput> = emptyList(),
    val trackerListings: List<CloudTrackerListing> = emptyList(),
    val sourceSignals: List<CloudSourceAvailabilitySignal> = emptyList(),
)

@Serializable
data class CloudBatchContributeRequest(
    val items: List<CloudBatchContributeItem>,
)

@Serializable
data class CloudBatchContributeResponse(
    val processed: Int = 0,
    val skipped: Int = 0,
    val chaptersSynced: Int = 0,
    val workIds: List<String> = emptyList(),
    val works: List<CloudWorkSummary> = emptyList(),
)

@Serializable
data class CloudWorkSummary(
    val workId: String,
    val canonicalTitle: String,
    val averageRating: Double = 0.0,
    val ratingCount: Int = 0,
    val commentCount: Int = 0,
    val userRating: Int? = null,
    val author: String? = null,
    val synopsis: String? = null,
    val status: String? = null,
    val releaseYear: Int? = null,
    val coverUrl: String? = null,
    val tags: List<String> = emptyList(),
    val externalIds: WireExternalIds? = null,
)

@Serializable
data class CloudReview(
    val workId: String,
    val authorHandle: String,
    val stars: Int,
    val review: String,
    val updatedAtMs: Long = 0L,
)

@Serializable
data class CloudReviewsResponse(
    val reviews: List<CloudReview> = emptyList(),
)

@Serializable
data class CloudComment(
    val id: String,
    val workId: String,
    val chapterNumber: Double? = null,
    val authorHandle: String,
    val body: String,
    val isSpoiler: Boolean = false,
    val createdAtMs: Long = 0L,
    val likeCount: Int = 0,
    val viewerLiked: Boolean = false,
    val isOwn: Boolean = false,
)

@Serializable
data class CloudCommentsResponse(
    val comments: List<CloudComment> = emptyList(),
)

@Serializable
data class CloudCommentVoteResponse(
    val commentId: String,
    val liked: Boolean,
    val likeCount: Int = 0,
)

@Serializable
data class CloudReportCommentRequest(
    val reason: String? = null,
)

@Serializable
data class CloudReportCommentResponse(
    val commentId: String,
    val reported: Boolean = false,
    val hidden: Boolean = false,
)

@Serializable
data class CloudChapterCommentCount(
    val chapterNumber: Double,
    val count: Int = 0,
)

@Serializable
data class CloudChapterCountsResponse(
    val counts: List<CloudChapterCommentCount> = emptyList(),
)

@Serializable
data class CloudRateRequest(
    val stars: Int,
    val review: String? = null,
)

@Serializable
data class CloudPostCommentRequest(
    val body: String,
    val chapterNumber: Double? = null,
    val isSpoiler: Boolean = false,
)

/**
 * Opt-in client for `glc-works/komikumo-cloud` canonical catalog, ratings, reviews, and
 * per-manga/chapter spoiler-tagged comments (with upvotes, Top/New sorting, own-delete,
 * and anti-spam reporting). Zero chapters or manga pages are ever transmitted.
 *
 * Security: sends ONLY short-lived GLC OIDC access JWTs (automatically refreshed via
 * [GlcOidcAuthClient.obtainFreshAccessToken]); never transmits refresh tokens or WebDAV passwords.
 */
@Inject
@SingleIn(AppScope::class)
class MsyncCloudClient(
    @SyncHttpClient private val httpClient: OkHttpClient,
    private val syncPreferences: SyncPreferences,
    private val credentialStore: SyncCredentialStore,
    private val glcOidcAuthClient: GlcOidcAuthClient,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun isEnabled(): Boolean = syncPreferences.communityCatalogEnabled.get()

    fun hasAuthToken(): Boolean =
        credentialStore.getSecret(SyncCredentialStore.KEY_OIDC_ACCESS_TOKEN)?.isNotBlank() == true ||
            credentialStore.getSecret(SyncCredentialStore.KEY_OIDC_REFRESH_TOKEN)?.isNotBlank() == true

    internal fun baseUrl(): String? = normalizeBaseUrl(syncPreferences.msyncCloudBaseUrl.get())

    private fun encodedSegment(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

    private suspend fun executeWithAuthRetry(
        requireAuth: Boolean,
        buildRequest: (token: String?) -> Request,
    ): Pair<Int, String>? {
        val initialToken = glcOidcAuthClient.obtainFreshAccessToken(forceRefresh = false)
        if (requireAuth && initialToken == null) return null

        val first = runCatching {
            httpClient.newCall(buildRequest(initialToken)).execute().use { resp ->
                resp.code to resp.body.string()
            }
        }.getOrNull() ?: return null

        if (first.first == 401 && initialToken != null) {
            val refreshed = glcOidcAuthClient.obtainFreshAccessToken(forceRefresh = true) ?: return first
            return runCatching {
                httpClient.newCall(buildRequest(refreshed)).execute().use { resp ->
                    resp.code to resp.body.string()
                }
            }.getOrNull()
        }
        return first
    }

    suspend fun resolveWork(
        title: String,
        author: String?,
        fingerprint: CanonicalWorkFingerprint,
        synopsis: String? = null,
        status: String? = null,
        coverUrl: String? = null,
    ): CloudWorkSummary? {
        if (!isEnabled()) return null
        val base = baseUrl() ?: return null
        return withContext(Dispatchers.IO) {
            val payload = json.encodeToString(
                CloudWorkResolveRequest.serializer(),
                CloudWorkResolveRequest(
                    title = title,
                    author = author,
                    fingerprint = fingerprint,
                    synopsis = synopsis,
                    status = status,
                    coverUrl = coverUrl,
                ),
            )
            val (code, body) = executeWithAuthRetry(requireAuth = false) { token ->
                Request.Builder()
                    .url("$base/v1/works/resolve")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Accept", "application/json")
                    .apply { if (token != null) header("Authorization", "Bearer $token") }
                    .build()
            } ?: return@withContext null
            if (code !in 200..299) return@withContext null
            runCatching { json.decodeFromString(CloudWorkSummary.serializer(), body) }.getOrNull()
        }
    }

    suspend fun syncWorkChapters(
        workId: String,
        chapters: List<CloudChapterMetadataInput>,
    ): CloudSyncChaptersResponse? {
        if (!isEnabled() || chapters.isEmpty()) return null
        val base = baseUrl() ?: return null
        val safeId = encodedSegment(workId)
        return withContext(Dispatchers.IO) {
            val payload = json.encodeToString(
                CloudSyncChaptersRequest.serializer(),
                CloudSyncChaptersRequest(chapters = chapters),
            )
            val (code, body) = executeWithAuthRetry(requireAuth = false) { token ->
                Request.Builder()
                    .url("$base/v1/works/$safeId/chapters/sync")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Accept", "application/json")
                    .apply { if (token != null) header("Authorization", "Bearer $token") }
                    .build()
            } ?: return@withContext null
            if (code !in 200..299) return@withContext null
            runCatching {
                json.decodeFromString(CloudSyncChaptersResponse.serializer(), body)
            }.getOrNull()
        }
    }

    suspend fun checkCatalog(
        items: List<CloudCatalogCheckItem>,
    ): CloudCatalogCheckResponse? {
        if (!isEnabled() || items.isEmpty()) return null
        val base = baseUrl() ?: return null
        return withContext(Dispatchers.IO) {
            val payload = json.encodeToString(
                CloudCatalogCheckRequest.serializer(),
                CloudCatalogCheckRequest(items = items),
            )
            val (code, body) = executeWithAuthRetry(requireAuth = false) { token ->
                Request.Builder()
                    .url("$base/v1/works/catalog-check")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Accept", "application/json")
                    .apply { if (token != null) header("Authorization", "Bearer $token") }
                    .build()
            } ?: return@withContext null
            if (code !in 200..299) return@withContext null
            runCatching {
                json.decodeFromString(CloudCatalogCheckResponse.serializer(), body)
            }.getOrNull()
        }
    }

    suspend fun contributeWorksBatch(
        items: List<CloudBatchContributeItem>,
    ): CloudBatchContributeResponse? {
        if (!isEnabled() || items.isEmpty()) return null
        val base = baseUrl() ?: return null
        return withContext(Dispatchers.IO) {
            val payload = json.encodeToString(
                CloudBatchContributeRequest.serializer(),
                CloudBatchContributeRequest(items = items),
            )
            val batchResp = executeWithAuthRetry(requireAuth = false) { token ->
                Request.Builder()
                    .url("$base/v1/works/contribute-batch")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Accept", "application/json")
                    .apply { if (token != null) header("Authorization", "Bearer $token") }
                    .build()
            } ?: return@withContext null

            val (code, body) = batchResp
            if (code in 200..299) {
                return@withContext runCatching {
                    json.decodeFromString(CloudBatchContributeResponse.serializer(), body)
                }.getOrNull()
            }
            if (code != 404 && code != 405) {
                return@withContext null
            }

            // Backward-compatible throttled fallback when talking to an older msync-api without /contribute-batch
            var processed = 0
            var chaptersSynced = 0
            val workIds = mutableListOf<String>()
            val works = mutableListOf<CloudWorkSummary>()
            for (item in items) {
                val summary = resolveWork(
                    title = item.title,
                    author = item.author,
                    fingerprint = item.fingerprint,
                    synopsis = item.synopsis,
                    status = item.status,
                    coverUrl = item.coverUrl,
                )
                if (summary != null) {
                    processed++
                    workIds += summary.workId
                    works += summary
                    if (item.chapters.isNotEmpty()) {
                        val synced = syncWorkChapters(summary.workId, item.chapters)
                        if (synced != null) {
                            chaptersSynced += synced.syncedCount
                        }
                    }
                }
                delay(FALLBACK_ITEM_DELAY_MS)
            }
            CloudBatchContributeResponse(
                processed = processed,
                skipped = items.size - processed,
                chaptersSynced = chaptersSynced,
                workIds = workIds,
                works = works,
            )
        }
    }

    suspend fun fetchReviews(workId: String): List<CloudReview> {
        if (!isEnabled()) return emptyList()
        val base = baseUrl() ?: return emptyList()
        val safeId = encodedSegment(workId)
        return withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url("$base/v1/works/$safeId/reviews")
                    .get()
                    .header("Accept", "application/json")
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching emptyList()
                    json.decodeFromString(CloudReviewsResponse.serializer(), resp.body.string()).reviews
                }
            }.getOrDefault(emptyList())
        }
    }

    suspend fun fetchChapterCounts(workId: String): Map<Double, Int> {
        if (!isEnabled()) return emptyMap()
        val base = baseUrl() ?: return emptyMap()
        val safeId = encodedSegment(workId)
        return withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url("$base/v1/works/$safeId/chapters/counts")
                    .get()
                    .header("Accept", "application/json")
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching emptyMap()
                    json.decodeFromString(CloudChapterCountsResponse.serializer(), resp.body.string())
                        .counts
                        .associate { it.chapterNumber to it.count }
                }
            }.getOrDefault(emptyMap())
        }
    }

    suspend fun fetchComments(
        workId: String,
        chapterNumber: Double? = null,
        sort: CloudCommentSort = CloudCommentSort.NEW,
    ): List<CloudComment> {
        if (!isEnabled()) return emptyList()
        val base = baseUrl() ?: return emptyList()
        val safeId = encodedSegment(workId)
        return withContext(Dispatchers.IO) {
            val params = buildList {
                if (chapterNumber != null) add("chapter=$chapterNumber")
                if (sort != CloudCommentSort.NEW) add("sort=${sort.queryValue}")
            }
            val query = if (params.isEmpty()) "" else "?${params.joinToString("&")}"
            val (code, body) = executeWithAuthRetry(requireAuth = false) { token ->
                Request.Builder()
                    .url("$base/v1/works/$safeId/comments$query")
                    .get()
                    .header("Accept", "application/json")
                    .apply { if (token != null) header("Authorization", "Bearer $token") }
                    .build()
            } ?: return@withContext emptyList()
            if (code !in 200..299) return@withContext emptyList()
            runCatching {
                json.decodeFromString(CloudCommentsResponse.serializer(), body).comments
            }.getOrDefault(emptyList())
        }
    }

    suspend fun submitRating(workId: String, stars: Int, review: String? = null): CloudWorkSummary? {
        if (!isEnabled()) return null
        val base = baseUrl() ?: return null
        val safeId = encodedSegment(workId)
        val clamped = stars.coerceIn(1, 5)
        return withContext(Dispatchers.IO) {
            val payload = json.encodeToString(
                CloudRateRequest.serializer(),
                CloudRateRequest(stars = clamped, review = review?.trim()?.ifEmpty { null }),
            )
            val (code, body) = executeWithAuthRetry(requireAuth = true) { token ->
                Request.Builder()
                    .url("$base/v1/works/$safeId/rating")
                    .put(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Authorization", "Bearer $token")
                    .header("Accept", "application/json")
                    .build()
            } ?: return@withContext null
            if (code !in 200..299) return@withContext null
            runCatching { json.decodeFromString(CloudWorkSummary.serializer(), body) }.getOrNull()
        }
    }

    suspend fun postComment(
        workId: String,
        body: String,
        chapterNumber: Double? = null,
        isSpoiler: Boolean = false,
    ): CloudComment? {
        if (!isEnabled()) return null
        val base = baseUrl() ?: return null
        val safeId = encodedSegment(workId)
        val clean = body.trim()
        if (clean.isEmpty()) return null
        return withContext(Dispatchers.IO) {
            val payload = json.encodeToString(
                CloudPostCommentRequest.serializer(),
                CloudPostCommentRequest(
                    body = clean,
                    chapterNumber = chapterNumber,
                    isSpoiler = isSpoiler,
                ),
            )
            val (code, respBody) = executeWithAuthRetry(requireAuth = true) { token ->
                Request.Builder()
                    .url("$base/v1/works/$safeId/comments")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Authorization", "Bearer $token")
                    .header("Accept", "application/json")
                    .build()
            } ?: return@withContext null
            if (code !in 200..299) return@withContext null
            runCatching { json.decodeFromString(CloudComment.serializer(), respBody) }.getOrNull()
        }
    }

    suspend fun toggleCommentVote(workId: String, commentId: String): CloudCommentVoteResponse? {
        if (!isEnabled()) return null
        val base = baseUrl() ?: return null
        val safeWork = encodedSegment(workId)
        val safeComment = encodedSegment(commentId)
        return withContext(Dispatchers.IO) {
            val (code, respBody) = executeWithAuthRetry(requireAuth = true) { token ->
                Request.Builder()
                    .url("$base/v1/works/$safeWork/comments/$safeComment/vote")
                    .post("{}".toRequestBody(JSON_MEDIA_TYPE))
                    .header("Authorization", "Bearer $token")
                    .header("Accept", "application/json")
                    .build()
            } ?: return@withContext null
            if (code !in 200..299) return@withContext null
            runCatching {
                json.decodeFromString(CloudCommentVoteResponse.serializer(), respBody)
            }.getOrNull()
        }
    }

    suspend fun deleteComment(workId: String, commentId: String): Boolean {
        if (!isEnabled()) return false
        val base = baseUrl() ?: return false
        val safeWork = encodedSegment(workId)
        val safeComment = encodedSegment(commentId)
        return withContext(Dispatchers.IO) {
            val (code, _) = executeWithAuthRetry(requireAuth = true) { token ->
                Request.Builder()
                    .url("$base/v1/works/$safeWork/comments/$safeComment")
                    .delete()
                    .header("Authorization", "Bearer $token")
                    .build()
            } ?: return@withContext false
            code in 200..299
        }
    }

    suspend fun reportComment(
        workId: String,
        commentId: String,
        reason: String = "spam",
    ): CloudReportCommentResponse? {
        if (!isEnabled()) return null
        val base = baseUrl() ?: return null
        val safeWork = encodedSegment(workId)
        val safeComment = encodedSegment(commentId)
        return withContext(Dispatchers.IO) {
            val payload = json.encodeToString(
                CloudReportCommentRequest.serializer(),
                CloudReportCommentRequest(reason = reason),
            )
            val (code, respBody) = executeWithAuthRetry(requireAuth = true) { token ->
                Request.Builder()
                    .url("$base/v1/works/$safeWork/comments/$safeComment/report")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Authorization", "Bearer $token")
                    .header("Accept", "application/json")
                    .build()
            } ?: return@withContext null
            if (code !in 200..299) return@withContext null
            runCatching {
                json.decodeFromString(CloudReportCommentResponse.serializer(), respBody)
            }.getOrNull()
        }
    }

    suspend fun fetchWorkDetails(workId: String): CloudWorkDetailsResponse? {
        if (!isEnabled()) return null
        val base = baseUrl() ?: return null
        val safeWork = encodedSegment(workId.trim())
        if (safeWork.isEmpty()) return null
        return withContext(Dispatchers.IO) {
            val (code, respBody) = executeWithAuthRetry(requireAuth = false) { token ->
                Request.Builder()
                    .url("$base/v1/works/$safeWork/details")
                    .get()
                    .header("Accept", "application/json")
                    .apply {
                        if (token != null) header("Authorization", "Bearer $token")
                    }
                    .build()
            } ?: return@withContext null
            if (code !in 200..299) return@withContext null
            runCatching {
                json.decodeFromString(CloudWorkDetailsResponse.serializer(), respBody)
            }.getOrNull()
        }
    }

    suspend fun fetchGenres(
        parent: String? = null,
        limit: Int = 36,
    ): List<CloudGenreCount> {
        if (!isEnabled()) return emptyList()
        val base = baseUrl() ?: return emptyList()
        val params = buildList {
            parent?.trim()?.takeIf { it.isNotEmpty() }?.let { add("parent=${encodedSegment(it)}") }
            add("limit=${limit.coerceIn(1, 100)}")
        }
        val query = if (params.isEmpty()) "" else "?${params.joinToString("&")}"
        return withContext(Dispatchers.IO) {
            val (code, respBody) = executeWithAuthRetry(requireAuth = false) { token ->
                Request.Builder()
                    .url("$base/v1/genres$query")
                    .get()
                    .header("Accept", "application/json")
                    .apply { if (token != null) header("Authorization", "Bearer $token") }
                    .build()
            } ?: return@withContext emptyList()
            if (code !in 200..299) return@withContext emptyList()
            runCatching {
                json.decodeFromString(CloudGenreListResponse.serializer(), respBody).genres
            }.getOrDefault(emptyList())
        }
    }

    suspend fun fetchRankings(
        genre: String? = null,
        subgenre: String? = null,
        format: String? = null,
        limit: Int = 10,
    ): List<CloudRankedWorkEntry> {
        if (!isEnabled()) return emptyList()
        val base = baseUrl() ?: return emptyList()
        val params = buildList {
            genre?.trim()?.takeIf { it.isNotEmpty() }?.let { add("genre=${encodedSegment(it)}") }
            subgenre?.trim()?.takeIf { it.isNotEmpty() }?.let { add("subgenre=${encodedSegment(it)}") }
            format?.trim()?.takeIf { it.isNotEmpty() }?.let { add("format=${encodedSegment(it)}") }
            add("limit=${limit.coerceIn(1, 25)}")
        }
        val query = if (params.isEmpty()) "" else "?${params.joinToString("&")}"
        return withContext(Dispatchers.IO) {
            val (code, respBody) = executeWithAuthRetry(requireAuth = false) { token ->
                Request.Builder()
                    .url("$base/v1/rankings$query")
                    .get()
                    .header("Accept", "application/json")
                    .apply { if (token != null) header("Authorization", "Bearer $token") }
                    .build()
            } ?: return@withContext emptyList()
            if (code !in 200..299) return@withContext emptyList()
            runCatching {
                json.decodeFromString(CloudRankingsResponse.serializer(), respBody).rankings
            }.getOrDefault(emptyList())
        }
    }

    suspend fun fetchMyLibrary(status: String? = null): List<CloudUserLibraryEntry> {
        if (!isEnabled() || !hasAuthToken()) return emptyList()
        val base = baseUrl() ?: return emptyList()
        val query = status?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { "?status=${encodedSegment(it)}" }
            .orEmpty()
        return withContext(Dispatchers.IO) {
            val (code, respBody) = executeWithAuthRetry(requireAuth = true) { token ->
                Request.Builder()
                    .url("$base/v1/me/library$query")
                    .get()
                    .header("Authorization", "Bearer $token")
                    .header("Accept", "application/json")
                    .build()
            } ?: return@withContext emptyList()
            if (code !in 200..299) return@withContext emptyList()
            runCatching {
                json.decodeFromString(CloudUserLibraryResponse.serializer(), respBody).entries
            }.getOrDefault(emptyList())
        }
    }

    suspend fun upsertMyLibrary(
        workId: String,
        status: String? = null,
        progressChapter: Double? = null,
        isFavorite: Boolean? = null,
    ): Boolean {
        if (!isEnabled() || !hasAuthToken()) return false
        val base = baseUrl() ?: return false
        val safeWork = encodedSegment(workId.trim())
        if (safeWork.isEmpty()) return false
        return withContext(Dispatchers.IO) {
            val payload = json.encodeToString(
                CloudUpsertUserLibraryRequest.serializer(),
                CloudUpsertUserLibraryRequest(
                    status = status,
                    progressChapter = progressChapter,
                    isFavorite = isFavorite,
                ),
            )
            val (code, _) = executeWithAuthRetry(requireAuth = true) { token ->
                Request.Builder()
                    .url("$base/v1/me/library/$safeWork")
                    .put(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Authorization", "Bearer $token")
                    .header("Accept", "application/json")
                    .build()
            } ?: return@withContext false
            code in 200..299
        }
    }

    fun resolveCoverUrl(rawCover: String?): String? {
        val trimmed = rawCover?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("https://") || trimmed.startsWith("http://")) return trimmed
        if (trimmed.startsWith("/")) {
            val base = baseUrl() ?: SyncPreferences.DEFAULT_MSYNC_CLOUD_URL
            return "${base.trimEnd('/')}$trimmed"
        }
        return null
    }

    suspend fun fetchUserList(idOrSlug: String): CloudUserListDetailResponse? {
        if (!isEnabled()) return null
        val base = baseUrl() ?: return null
        val safeSlug = encodedSegment(idOrSlug.trim())
        if (safeSlug.isEmpty()) return null
        return withContext(Dispatchers.IO) {
            val (code, respBody) = executeWithAuthRetry(requireAuth = false) { token ->
                Request.Builder()
                    .url("$base/v1/lists/$safeSlug")
                    .get()
                    .header("Accept", "application/json")
                    .apply { if (token != null) header("Authorization", "Bearer $token") }
                    .build()
            } ?: return@withContext null
            if (code !in 200..299) return@withContext null
            runCatching {
                json.decodeFromString(CloudUserListDetailResponse.serializer(), respBody)
            }.getOrNull()
        }
    }

    suspend fun fetchMyLists(): CloudMyListsResponse? {
        if (!isEnabled() || !hasAuthToken()) return null
        val base = baseUrl() ?: return null
        return withContext(Dispatchers.IO) {
            val (code, respBody) = executeWithAuthRetry(requireAuth = true) { token ->
                Request.Builder()
                    .url("$base/v1/me/lists")
                    .get()
                    .header("Authorization", "Bearer $token")
                    .header("Accept", "application/json")
                    .build()
            } ?: return@withContext null
            if (code !in 200..299) return@withContext null
            runCatching {
                json.decodeFromString(CloudMyListsResponse.serializer(), respBody)
            }.getOrNull()
        }
    }

    suspend fun syncCategoryLists(
        categories: List<CloudSyncCategoryListInput>,
    ): List<CloudUserListSummary>? {
        if (!isEnabled() || !hasAuthToken() || categories.isEmpty()) return null
        val base = baseUrl() ?: return null
        return withContext(Dispatchers.IO) {
            val payload = json.encodeToString(
                CloudSyncCategoriesRequest.serializer(),
                CloudSyncCategoriesRequest(categories = categories),
            )
            val (code, respBody) = executeWithAuthRetry(requireAuth = true) { token ->
                Request.Builder()
                    .url("$base/v1/me/lists/sync-categories")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Authorization", "Bearer $token")
                    .header("Accept", "application/json")
                    .build()
            } ?: return@withContext null
            if (code !in 200..299) return@withContext null
            runCatching {
                json.decodeFromString(CloudSyncCategoriesResponse.serializer(), respBody).lists
            }.getOrNull()
        }
    }

    suspend fun updateUserList(
        listId: String,
        req: CloudUpdateUserListRequest,
    ): CloudUserListSummary? {
        if (!isEnabled() || !hasAuthToken()) return null
        val base = baseUrl() ?: return null
        val safeId = encodedSegment(listId.trim())
        if (safeId.isEmpty()) return null
        return withContext(Dispatchers.IO) {
            val payload = json.encodeToString(CloudUpdateUserListRequest.serializer(), req)
            val (code, respBody) = executeWithAuthRetry(requireAuth = true) { token ->
                Request.Builder()
                    .url("$base/v1/me/lists/$safeId")
                    .patch(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Authorization", "Bearer $token")
                    .header("Accept", "application/json")
                    .build()
            } ?: return@withContext null
            if (code !in 200..299) return@withContext null
            runCatching {
                json.decodeFromString(CloudUserListSummary.serializer(), respBody)
            }.getOrNull()
        }
    }

    suspend fun toggleFollowList(idOrSlug: String): CloudFollowListResponse? {
        if (!isEnabled() || !hasAuthToken()) return null
        val base = baseUrl() ?: return null
        val safeSlug = encodedSegment(idOrSlug.trim())
        if (safeSlug.isEmpty()) return null
        return withContext(Dispatchers.IO) {
            val (code, respBody) = executeWithAuthRetry(requireAuth = true) { token ->
                Request.Builder()
                    .url("$base/v1/lists/$safeSlug/follow")
                    .post("{}".toRequestBody(JSON_MEDIA_TYPE))
                    .header("Authorization", "Bearer $token")
                    .header("Accept", "application/json")
                    .build()
            } ?: return@withContext null
            if (code !in 200..299) return@withContext null
            runCatching {
                json.decodeFromString(CloudFollowListResponse.serializer(), respBody)
            }.getOrNull()
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val LEGACY_DEFAULT_URLS = setOf(
            "https://cloud.glcode.id",
            "https://msync-api.glcode.id",
            "https://komikumo-api.glcode.id",
        )
        private const val FALLBACK_ITEM_DELAY_MS = 220L

        internal fun normalizeBaseUrl(rawUrl: String): String? {
            val trimmed = rawUrl.trim().trimEnd('/')
            val resolved = when {
                trimmed.isEmpty() -> SyncPreferences.DEFAULT_MSYNC_CLOUD_URL
                LEGACY_DEFAULT_URLS.any { trimmed.equals(it, ignoreCase = true) } ->
                    SyncPreferences.DEFAULT_MSYNC_CLOUD_URL
                else -> trimmed
            }
            return resolved.takeIf {
                it.startsWith("https://") ||
                    it.startsWith("http://127.0.0.1") ||
                    it.startsWith("http://10.0.2.2") ||
                    it.startsWith("http://localhost")
            }
        }
    }
}
