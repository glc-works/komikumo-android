package mihon.feature.social

import eu.kanade.tachiyomi.source.model.SManga
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import mihon.feature.profile.DEFAULT_PROFILE_ID
import mihon.feature.profile.ProfileConfig
import mihon.feature.profile.ProfileRegistry
import mihon.feature.profile.ProfileState
import mihon.sync.config.SyncPreferences
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

class MsyncCloudClientTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `normalizeBaseUrl auto-migrates legacy cloud glcode url and preserves custom hosts`() {
        MsyncCloudClient.normalizeBaseUrl("") shouldBe SyncPreferences.DEFAULT_MSYNC_CLOUD_URL
        MsyncCloudClient.normalizeBaseUrl("https://cloud.glcode.id") shouldBe "https://api.komikumo.com"
        MsyncCloudClient.normalizeBaseUrl("https://cloud.glcode.id/") shouldBe "https://api.komikumo.com"
        MsyncCloudClient.normalizeBaseUrl("https://msync-api.glcode.id") shouldBe "https://api.komikumo.com"
        MsyncCloudClient.normalizeBaseUrl("https://msync-api.glcode.id/") shouldBe "https://api.komikumo.com"
        MsyncCloudClient.normalizeBaseUrl("https://komikumo-api.glcode.id") shouldBe "https://api.komikumo.com"
        MsyncCloudClient.normalizeBaseUrl("https://my-selfhost.example/api/") shouldBe "https://my-selfhost.example/api"
        MsyncCloudClient.normalizeBaseUrl("http://10.0.2.2:8080") shouldBe "http://10.0.2.2:8080"
        // Plain HTTP non-local hosts are rejected
        MsyncCloudClient.normalizeBaseUrl("http://insecure.example.com").shouldBeNull()
    }

    @Test
    fun `Social v2 wire models deserialize votes, isOwn, chapter counts, and reports`() {
        val commentsJson = """
            {
              "comments": [
                {
                  "id": "cmt_1",
                  "workId": "wrk_1",
                  "chapterNumber": 45.5,
                  "authorHandle": "dexa",
                  "body": "Peak chapter",
                  "isSpoiler": true,
                  "createdAtMs": 1700000000000,
                  "likeCount": 12,
                  "viewerLiked": true,
                  "isOwn": true
                }
              ]
            }
        """.trimIndent()
        val parsed = json.decodeFromString(CloudCommentsResponse.serializer(), commentsJson)
        parsed.comments.size shouldBe 1
        parsed.comments[0].authorHandle shouldBe "dexa"
        parsed.comments[0].likeCount shouldBe 12
        parsed.comments[0].viewerLiked shouldBe true
        parsed.comments[0].isOwn shouldBe true

        val vote = json.decodeFromString(
            CloudCommentVoteResponse.serializer(),
            """{"commentId":"cmt_1","liked":false,"likeCount":11}""",
        )
        vote.liked shouldBe false
        vote.likeCount shouldBe 11

        val counts = json.decodeFromString(
            CloudChapterCountsResponse.serializer(),
            """{"counts":[{"chapterNumber":45.0,"count":7}]}""",
        )
        counts.counts.single().count shouldBe 7

        val report = json.decodeFromString(
            CloudReportCommentResponse.serializer(),
            """{"commentId":"cmt_1","reported":true,"hidden":false}""",
        )
        report.reported shouldBe true
        report.hidden shouldBe false

        val batchResp = json.decodeFromString(
            CloudBatchContributeResponse.serializer(),
            """
            {
              "processed": 3,
              "skipped": 1,
              "chaptersSynced": 42,
              "workIds": ["wrk_1", "wrk_2", "wrk_3"],
              "works": [
                {
                  "workId": "wrk_1",
                  "canonicalTitle": "Solo Leveling",
                  "author": "Chugong",
                  "tags": ["manhwa", "action"],
                  "externalIds": { "anilist": 105398, "mal": 121496 }
                }
              ]
            }
            """.trimIndent(),
        )
        batchResp.processed shouldBe 3
        batchResp.skipped shouldBe 1
        batchResp.chaptersSynced shouldBe 42
        batchResp.workIds.size shouldBe 3
        batchResp.works.size shouldBe 1
        batchResp.works[0].externalIds?.anilist shouldBe 105398L
        batchResp.works[0].externalIds?.mal shouldBe 121496L

        val anchorTokens = CatalogContributionMapper.toAnchorTokens(
            CloudNormalizedAnchor(
                workId = "wrk_1",
                canonicalTitle = "Solo Leveling",
                externalIds = batchResp.works[0].externalIds,
                canonicalTags = batchResp.works[0].tags,
            ),
        )
        anchorTokens shouldBe setOf("cloud:wrk_1", "1:121496", "2:105398")
    }

    @Test
    fun `CatalogContributionMapper blocks hidden vault profiles and NSFW genres and sanitizes chapters`() {
        val publicProfile = ProfileState()
        val vaultProfile = ProfileState(
            registry = ProfileRegistry(
                profiles = listOf(
                    ProfileConfig.defaultProfile(),
                    ProfileConfig(
                        profileId = "vault_1",
                        displayName = "Vault",
                        isHidden = true,
                        isNsfwVault = true,
                        categoryIds = setOf(99L),
                    ),
                ),
            ),
            activeProfileId = "vault_1",
        )
        val defaultWithVaultClaimed = vaultProfile.copy(activeProfileId = DEFAULT_PROFILE_ID)

        val publicManga = Manga.create().copy(
            id = 1L,
            title = "Solo Leveling",
            author = "Chugong",
            description = "Weakest hunter.",
            genre = listOf("Action", "Fantasy"),
            status = tachiyomi.domain.manga.model.MangaStatus.Completed,
            thumbnailUrl = "https://cdn.example/cover.webp",
        )
        val nsfwManga = publicManga.copy(id = 2L, title = "Secret Adult", genre = listOf("Hentai"))

        CatalogContributionMapper.isPublicIndexable(publicManga, publicProfile, emptyList()) shouldBe true
        CatalogContributionMapper.isPublicIndexable(publicManga, vaultProfile, setOf(99L)) shouldBe false
        // Vault-claimed category manga must never leak even while default profile is active
        CatalogContributionMapper.isPublicIndexable(publicManga, defaultWithVaultClaimed, setOf(99L)) shouldBe false
        CatalogContributionMapper.isPublicIndexable(nsfwManga, publicProfile, emptyList()) shouldBe false

        val chapters = listOf(
            Chapter.create().copy(
                id = 10L,
                number = "1",
                name = "Ch. 1 - Prologue",
                url = "https://pirate.example/ch1",
            ),
            Chapter.create().copy(
                id = 11L,
                number = "1",
                name = "",
                url = "https://pirate.example/ch1-dup",
            ),
            Chapter.create().copy(
                id = 12L,
                number = Chapter.NAN,
                name = "Unnumbered",
            ),
        )
        val mapped = CatalogContributionMapper.toChapterInputs(chapters)
        mapped.size shouldBe 1
        mapped[0].chapterNumber shouldBe 1.0
        mapped[0].chapterTitle shouldBe "Prologue"

        val item = CatalogContributionMapper.buildBatchItem(publicManga, emptyList(), chapters)!!
        item.status shouldBe "completed"
        item.coverUrl shouldBe "https://cdn.example/cover.webp"
        item.chapters.size shouldBe 1
        val digest1 = CatalogContributionMapper.computeDigest(item)
        val digest2 = CatalogContributionMapper.computeDigest(
            item.copy(
                chapters = item.chapters + CloudChapterMetadataInput(
                    chapterNumber = 2.0,
                    chapterTitle = "Awakening",
                ),
            ),
        )
        (digest1 != digest2) shouldBe true
    }

    @Test
    fun `CatalogContributionMapper builds opaque source signals and trims check-first payloads`() {
        val manga = Manga.create().copy(
            id = 42L,
            source = 777123456L,
            url = "https://scanlator.invalid/manga/solo-leveling",
            title = "Solo Leveling",
            author = "Chugong",
            description = "Weakest hunter.",
            thumbnailUrl = "https://cdn.example/solo.webp",
        )
        val tracks = listOf(
            tachiyomi.domain.track.model.Track(
                id = 1L,
                mangaId = 42L,
                trackerId = 2L,
                remoteId = 105398L,
                libraryId = null,
                title = "Ore dake Level Up na Ken",
                lastChapterRead = 100.0,
                totalChapters = 200L,
                status = 1L,
                score = 9.0,
                remoteUrl = "https://anilist.co/manga/105398",
                startDate = null,
                finishDate = null,
                private = false,
            ),
            tachiyomi.domain.track.model.Track(
                id = 2L,
                mangaId = 42L,
                trackerId = 1L,
                remoteId = 121496L,
                libraryId = null,
                title = "Private Track Should Be Skipped",
                lastChapterRead = 100.0,
                totalChapters = 200L,
                status = 1L,
                score = 9.0,
                remoteUrl = "https://myanimelist.net/manga/121496",
                startDate = null,
                finishDate = null,
                private = true,
            ),
        )
        val chapters = listOf(
            Chapter.create().copy(id = 1L, number = "1", name = "Ch. 1"),
            Chapter.create().copy(id = 2L, number = "2", name = "Ch. 2"),
            Chapter.create().copy(id = 3L, number = "3", name = "Ch. 3"),
        )

        val full = CatalogContributionMapper.buildBatchItem(manga, tracks, chapters)!!
        full.trackerListings.size shouldBe 1
        full.trackerListings[0].tracker shouldBe "anilist"
        full.trackerListings[0].listedTitle shouldBe "Ore dake Level Up na Ken"
        full.sourceSignals.size shouldBe 1
        full.sourceSignals[0].sourceKey shouldBe "mihon:777123456"
        full.sourceSignals[0].latestChapter shouldBe 3.0

        val checkJson = """
            {
              "results": [
                {
                  "key": "solo leveling",
                  "exists": true,
                  "needsMetadata": false,
                  "needsChapters": true,
                  "serverLatestChapter": 2.0,
                  "serverChapterCount": 2,
                  "aliases": ["Ore dake Level Up na Ken", "나 혼자만 레벨업"]
                }
              ]
            }
        """.trimIndent()
        val parsedCheck = json.decodeFromString(CloudCatalogCheckResponse.serializer(), checkJson)
        val check = parsedCheck.results.single()
        check.aliases.size shouldBe 2

        // Existing work with newer chapter: strips metadata and sends only ch > 2.0
        val trimmedDelta = CatalogContributionMapper.trimItemForCheckResult(
            fullItem = full,
            check = check,
            isFirstContribution = false,
        )!!
        trimmedDelta.synopsis.shouldBeNull()
        trimmedDelta.coverUrl.shouldBeNull()
        trimmedDelta.chapters.map { it.chapterNumber } shouldBe listOf(3.0)

        // Existing work completely up to date and already contributed before: skips completely
        val upToDateCheck = check.copy(needsChapters = false, serverLatestChapter = 3.0, serverChapterCount = 3)
        CatalogContributionMapper.trimItemForCheckResult(
            fullItem = full,
            check = upToDateCheck,
            isFirstContribution = false,
        ).shouldBeNull()

        // First-time contribution on up-to-date work: sends signal-only payload (no chapters/synopsis/cover)
        val signalOnly = CatalogContributionMapper.trimItemForCheckResult(
            fullItem = full,
            check = upToDateCheck,
            isFirstContribution = true,
        )!!
        signalOnly.chapters.size shouldBe 0
        signalOnly.synopsis.shouldBeNull()
        signalOnly.coverUrl.shouldBeNull()
        signalOnly.sourceSignals.size shouldBe 1
    }

    @Test
    fun `genres rankings personal library and extended details deserialize cleanly`() {
        val genres = json.decodeFromString(
            CloudGenreListResponse.serializer(),
            """{"genres":[{"tag":"action","count":140},{"tag":"fantasy","count":95}]}""",
        )
        genres.genres.size shouldBe 2
        genres.genres[0].tag shouldBe "action"
        genres.genres[0].count shouldBe 140

        val rankings = json.decodeFromString(
            CloudRankingsResponse.serializer(),
            """
            {
              "genre": "action",
              "rankings": [
                {
                  "rank": 1,
                  "readerCount": 420,
                  "sourceCount": 5,
                  "work": {
                    "workId": "wrk_1",
                    "canonicalTitle": "Solo Leveling",
                    "averageRating": 4.8,
                    "ratingCount": 90,
                    "tags": ["action", "fantasy"]
                  }
                }
              ]
            }
            """.trimIndent(),
        )
        rankings.rankings.size shouldBe 1
        rankings.rankings[0].rank shouldBe 1
        rankings.rankings[0].readerCount shouldBe 420
        rankings.rankings[0].work.canonicalTitle shouldBe "Solo Leveling"

        val myLib = json.decodeFromString(
            CloudUserLibraryResponse.serializer(),
            """
            {
              "entries": [
                {
                  "work": { "workId": "wrk_1", "canonicalTitle": "Solo Leveling" },
                  "status": "reading",
                  "progressChapter": 110.5,
                  "isFavorite": true,
                  "updatedAtMs": 1700000001000
                }
              ]
            }
            """.trimIndent(),
        )
        myLib.entries.size shouldBe 1
        myLib.entries[0].progressChapter shouldBe 110.5
        myLib.entries[0].isFavorite shouldBe true

        val details = json.decodeFromString(
            CloudWorkDetailsResponse.serializer(),
            """
            {
              "workId": "wrk_0123456789abcdef0123456789abcdef",
              "sourceAvailability": [
                { "sourceKey": "ext:1234", "lang": "en", "latestChapter": 150.0, "reportCount": 4, "updatedAtMs": 1700000002000 }
              ],
              "scoreDistribution": [1, 2, 5, 14, 40],
              "similarWorks": [
                { "workId": "wrk_2", "canonicalTitle": "Omniscient Reader", "coverUrl": "/v1/media/covers/cov_2.webp" }
              ]
            }
            """.trimIndent(),
        )
        details.scoreDistribution shouldBe listOf(1, 2, 5, 14, 40)
        details.sourceAvailability.size shouldBe 1
        details.similarWorks.size shouldBe 1

        val merged = mihon.feature.discovery.mergeRecommendations(
            primary = listOf(
                mihon.feature.manga.MangaRecommendation(101L, "Solo Leveling", null, 96),
                mihon.feature.manga.MangaRecommendation(202L, "Sousou no Frieren", null, 95),
            ),
            secondary = listOf(
                mihon.feature.manga.MangaRecommendation(102L, "solo leveling", null, 88),
                // Same AniList ID under a different English title must be deduplicated so LazyRow keys stay unique.
                mihon.feature.manga.MangaRecommendation(202L, "Frieren: Beyond Journey's End", null, 94),
                mihon.feature.manga.MangaRecommendation(303L, "Dandadan", null, 90),
            ),
        )
        merged.map { it.id } shouldBe listOf(101L, 202L, 303L)
        mihon.feature.discovery.resolveCloudCoverUrl(
            "/v1/media/covers/cov_2.webp",
            "https://msync-api.glcode.id/",
        ) shouldBe "https://msync-api.glcode.id/v1/media/covers/cov_2.webp"
    }

    @Test
    fun `UserList wire contracts match Rust serializer and SharedListMapper builds catalog entries`() {
        val detailJson = """
            {
              "list": {
                "listId": "lst_0123456789abcdef0123456789abcdef",
                "slug": "sports-terbaik-a1b2c3",
                "ownerHandle": "dexa",
                "title": "Sports Terbaik",
                "description": "Pilihan manga olahraga",
                "visibility": "public",
                "isNsfw": false,
                "sourceCategoryKey": "default:sports-terbaik",
                "itemCount": 1,
                "followerCount": 7,
                "previewCovers": ["/v1/media/covers/cov_1"],
                "isOwner": true,
                "isFollowing": false,
                "createdAtMs": 1700000000000,
                "updatedAtMs": 1700000005000
              },
              "items": [
                {
                  "work": {
                    "workId": "wrk_1",
                    "canonicalTitle": "Blue Lock",
                    "averageRating": 4.7,
                    "ratingCount": 42,
                    "commentCount": 5,
                    "author": "Muneyuki Kaneshiro",
                    "synopsis": "Ultimate striker project.",
                    "status": "ongoing",
                    "releaseYear": 2018,
                    "coverUrl": "/v1/media/covers/cov_1",
                    "tags": ["Sports", "Football"],
                    "externalIds": { "anilist": 106130, "mal": 114745 }
                  },
                  "position": 0,
                  "note": "Wajib baca",
                  "addedAtMs": 1700000001000
                }
              ]
            }
        """.trimIndent()

        val detail = json.decodeFromString(CloudUserListDetailResponse.serializer(), detailJson)
        detail.list.slug shouldBe "sports-terbaik-a1b2c3"
        detail.list.visibility shouldBe "public"
        detail.list.isNsfw shouldBe false
        detail.list.previewCovers shouldBe listOf("/v1/media/covers/cov_1")
        detail.items.size shouldBe 1
        detail.items[0].note shouldBe "Wajib baca"

        val syncJson = """
            {
              "lists": [
                {
                  "listId": "lst_1",
                  "slug": "vault-18-a1b2c3",
                  "ownerHandle": "dexa",
                  "title": "Koleksi 18+",
                  "visibility": "unlisted",
                  "isNsfw": true,
                  "itemCount": 3,
                  "followerCount": 0,
                  "previewCovers": [],
                  "isOwner": true,
                  "isFollowing": false,
                  "createdAtMs": 1,
                  "updatedAtMs": 2
                }
              ]
            }
        """.trimIndent()
        val syncResp = json.decodeFromString(CloudSyncCategoriesResponse.serializer(), syncJson)
        syncResp.lists.single().isNsfw shouldBe true
        syncResp.lists.single().visibility shouldBe "unlisted"

        SharedListMapper.parseListSlug("https://msync.glcode.id/l/sports-terbaik-a1b2c3") shouldBe
            "sports-terbaik-a1b2c3"
        SharedListMapper.parseListSlug("msync://list/peak-fiction-99") shouldBe "peak-fiction-99"
        SharedListMapper.parseListSlug("komikumo://list/peak-fiction-88") shouldBe "peak-fiction-88"
        SharedListMapper.parseListSlug("bare-slug-123") shouldBe "bare-slug-123"
        SharedListMapper.buildSourceCategoryKey("default", "Manhwa Action!") shouldBe "default:manhwa-action"

        val catalogManga = SharedListMapper.buildCatalogManga(
            work = detail.items[0].work,
            resolvedCoverUrl = "https://msync-api.glcode.id/v1/media/covers/cov_1",
            now = kotlin.time.Instant.fromEpochMilliseconds(1_700_000_000_000L),
        )
        catalogManga.source shouldBe MsyncCatalogSource.ID
        catalogManga.url shouldBe "/work/wrk_1"
        catalogManga.favorite shouldBe true
        catalogManga.initialized shouldBe true
        catalogManga.thumbnailUrl shouldBe "https://msync-api.glcode.id/v1/media/covers/cov_1"

        // Virtual MsyncCatalogSource must never trigger "missing extension" warnings in SourceAssistant
        val report = mihon.feature.library.analyzeMissingLibrarySources(
            libraryManga = listOf(catalogManga.copy(id = 42L)),
            isSourceInstalled = { false },
            resolveSourceName = { "Unknown" },
        )
        report.groups shouldBe emptyList()

        val followJson = """{"listId":"lst_1","following":true,"followerCount":19}"""
        val followResp = json.decodeFromString(CloudFollowListResponse.serializer(), followJson)
        followResp.listId shouldBe "lst_1"
        followResp.following shouldBe true
        followResp.followerCount shouldBe 19

        val localBindings = listOf(
            FollowedListBinding(
                listId = "lst_1",
                slug = "sports-terbaik-a1b2c3",
                title = "Sports Terbaik",
                categoryId = 10L,
                categoryName = "Sports Terbaik",
                profileId = "default",
                ownerHandle = "dexa",
                visibility = "public",
                followerCount = 12,
                itemCount = 5,
                lastSyncedUpdatedAtMs = 1000L,
            ),
        )
        val cloudFollowing = listOf(
            CloudUserListSummary(
                listId = "lst_1",
                slug = "sports-terbaik-a1b2c3",
                title = "Sports Terbaik",
                ownerHandle = "dexa",
                visibility = "public",
                followerCount = 19,
                updatedAtMs = 2000L,
            ),
            CloudUserListSummary(
                listId = "lst_2",
                slug = "seinen-top",
                title = "Seinen Top",
                ownerHandle = "mina",
                visibility = "public",
                followerCount = 4,
                isNsfw = false,
                updatedAtMs = 1500L,
            ),
            CloudUserListSummary(
                listId = "lst_3",
                slug = "nsfw-vault",
                title = "Vault 18+",
                ownerHandle = "mina",
                visibility = "unlisted",
                followerCount = 3,
                isNsfw = true,
                updatedAtMs = 1500L,
            ),
        )
        val due = SharedListMapper.selectFollowedListsNeedingRefresh(
            cloudFollowing = cloudFollowing,
            localBindings = localBindings,
            activeProfileId = "default",
            activeProfileIsPrivate = false,
        )
        due.map { it.cloudList.slug } shouldBe listOf("sports-terbaik-a1b2c3", "seinen-top")

        val categories = listOf(
            tachiyomi.domain.category.model.Category(id = 10L, name = "Sports Terbaik", order = 0L, flags = 0L),
            tachiyomi.domain.category.model.Category(id = 11L, name = "Favoritku", order = 1L, flags = 0L),
        )
        val meta = SharedListMetaState(
            followed = localBindings,
            owned = listOf(
                OwnedListMetaSnapshot(
                    listId = "lst_own",
                    slug = "favoritku",
                    sourceCategoryKey = "default:favoritku",
                    title = "Favoritku",
                    visibility = "public",
                    followerCount = 25,
                    itemCount = 10,
                ),
            ),
        )
        val badges = SharedListMapper.buildCategoryBadgeMap(categories, meta, "default")
        badges[10L]?.isFollowed shouldBe true
        badges[10L]?.followerCount shouldBe 12
        badges[10L]?.ownerHandle shouldBe "dexa"
        badges[11L]?.isOwner shouldBe true
        badges[11L]?.followerCount shouldBe 25
    }
}
