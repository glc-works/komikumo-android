package mihon.feature.tracking

import androidx.compose.runtime.Immutable
import eu.kanade.tachiyomi.data.track.anilist.Anilist
import eu.kanade.tachiyomi.data.track.myanimelist.MyAnimeList
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import tachiyomi.domain.manga.model.Manga

enum class TrackerImportStatus {
    READING,
    PLAN_TO_READ,
    REREADING,
    ON_HOLD,
    COMPLETED,
    DROPPED,
}

@Immutable
data class TrackerRemoteListEntry(
    val trackerId: Long,
    val remoteId: Long,
    val libraryId: Long? = null,
    val title: String,
    val altTitles: List<String> = emptyList(),
    val coverUrl: String? = null,
    val trackingUrl: String? = null,
    val status: TrackerImportStatus,
    val rawTrackerStatus: Long,
    val lastChapterRead: Double = 0.0,
    val totalChapters: Long = 0L,
    val score: Double = 0.0,
    val isAdult: Boolean = false,
)

/**
 * Implemented by trackers that support pulling the authenticated user's remote manga list
 * for guided import into the device library.
 */
interface TrackerListImportable {
    suspend fun fetchUserMangaList(): List<TrackerRemoteListEntry>
}

@Immutable
data class TrackerImportSourceCandidate(
    val sourceId: Long,
    val sourceName: String,
    val sourceLang: String,
    val manga: Manga,
    val confidence: Double,
)

@Immutable
data class TrackerImportMatchResult(
    val entry: TrackerRemoteListEntry,
    val candidates: List<TrackerImportSourceCandidate>,
    val selectedIndex: Int = 0,
) {
    val selectedCandidate: TrackerImportSourceCandidate?
        get() = candidates.getOrNull(selectedIndex)
}

/**
 * Pure JVM parsers for AniList GraphQL `MediaListCollection` and MyAnimeList `/users/@me/mangalist`
 * payloads so remote list import logic can be thoroughly unit-tested without network mocks.
 */
object TrackerListParsers {

    private val json = Json { ignoreUnknownKeys = true }

    fun parseAniListCollection(
        responseBody: String,
        trackerId: Long,
    ): List<TrackerRemoteListEntry> {
        val root = runCatching { json.parseToJsonElement(responseBody).jsonObject }.getOrNull()
            ?: return emptyList()
        val lists = root["data"]?.jsonObject
            ?.get("MediaListCollection")?.jsonObject
            ?.get("lists") as? JsonArray
            ?: return emptyList()

        val seenRemoteIds = HashSet<Long>()
        val results = mutableListOf<TrackerRemoteListEntry>()

        for (listElem in lists) {
            val entries = (listElem as? JsonObject)?.get("entries") as? JsonArray ?: continue
            for (entryElem in entries) {
                val entryObj = entryElem as? JsonObject ?: continue
                val media = entryObj["media"] as? JsonObject ?: continue
                val remoteId = media["id"]?.jsonPrimitive?.longOrNull ?: continue
                if (!seenRemoteIds.add(remoteId)) continue

                val titleObj = media["title"] as? JsonObject
                val english = titleObj?.get("english")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                val romaji = titleObj?.get("romaji")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                val nativeTitle = titleObj?.get("native")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                val primaryTitle = english ?: romaji ?: nativeTitle ?: continue
                val altTitles = listOfNotNull(romaji, english, nativeTitle)
                    .filterNot { it.equals(primaryTitle, ignoreCase = true) }
                    .distinct()

                val statusStr = entryObj["status"]?.jsonPrimitive?.contentOrNull?.uppercase().orEmpty()
                val (importStatus, rawStatus) = mapAniListStatus(statusStr)
                val coverObj = media["coverImage"] as? JsonObject
                val coverUrl = coverObj?.get("large")?.jsonPrimitive?.contentOrNull
                    ?: coverObj?.get("medium")?.jsonPrimitive?.contentOrNull

                results.add(
                    TrackerRemoteListEntry(
                        trackerId = trackerId,
                        remoteId = remoteId,
                        libraryId = entryObj["id"]?.jsonPrimitive?.longOrNull,
                        title = primaryTitle,
                        altTitles = altTitles,
                        coverUrl = coverUrl,
                        trackingUrl = media["siteUrl"]?.jsonPrimitive?.contentOrNull
                            ?: "https://anilist.co/manga/$remoteId",
                        status = importStatus,
                        rawTrackerStatus = rawStatus,
                        lastChapterRead = entryObj["progress"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                        totalChapters = media["chapters"]?.jsonPrimitive?.longOrNull ?: 0L,
                        score = entryObj["score"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                        isAdult = media["isAdult"]?.jsonPrimitive?.booleanOrNull == true,
                    ),
                )
            }
        }
        return results
    }

    data class MalPageParseResult(
        val entries: List<TrackerRemoteListEntry>,
        val hasNextPage: Boolean,
    )

    fun parseMalUserListPage(
        responseBody: String,
        trackerId: Long,
    ): MalPageParseResult {
        val root = runCatching { json.parseToJsonElement(responseBody).jsonObject }.getOrNull()
            ?: return MalPageParseResult(emptyList(), hasNextPage = false)
        val data = root["data"] as? JsonArray ?: return MalPageParseResult(emptyList(), hasNextPage = false)
        val hasNext = !root["paging"]?.jsonObject?.get("next")?.jsonPrimitive?.contentOrNull.isNullOrBlank()

        val results = data.mapNotNull { elem ->
            val itemObj = elem as? JsonObject ?: return@mapNotNull null
            val node = itemObj["node"] as? JsonObject ?: return@mapNotNull null
            val remoteId = node["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            val title = node["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null

            val listStatus = itemObj["list_status"] as? JsonObject
            val statusStr = listStatus?.get("status")?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
            val isRereading = listStatus?.get("is_rereading")?.jsonPrimitive?.booleanOrNull == true
            val (importStatus, rawStatus) = mapMalStatus(statusStr, isRereading)

            val picObj = node["main_picture"] as? JsonObject
            val coverUrl = picObj?.get("large")?.jsonPrimitive?.contentOrNull
                ?: picObj?.get("medium")?.jsonPrimitive?.contentOrNull
            val nsfwStr = node["nsfw"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()

            TrackerRemoteListEntry(
                trackerId = trackerId,
                remoteId = remoteId,
                title = title,
                coverUrl = coverUrl,
                trackingUrl = "https://myanimelist.net/manga/$remoteId",
                status = importStatus,
                rawTrackerStatus = rawStatus,
                lastChapterRead = listStatus?.get("num_chapters_read")?.jsonPrimitive?.doubleOrNull ?: 0.0,
                totalChapters = node["num_chapters"]?.jsonPrimitive?.longOrNull ?: 0L,
                score = listStatus?.get("score")?.jsonPrimitive?.doubleOrNull ?: 0.0,
                isAdult = nsfwStr == "black",
            )
        }
        return MalPageParseResult(entries = results, hasNextPage = hasNext)
    }

    private fun mapAniListStatus(status: String): Pair<TrackerImportStatus, Long> = when (status) {
        "CURRENT" -> TrackerImportStatus.READING to Anilist.READING
        "PLANNING" -> TrackerImportStatus.PLAN_TO_READ to Anilist.PLAN_TO_READ
        "COMPLETED" -> TrackerImportStatus.COMPLETED to Anilist.COMPLETED
        "PAUSED" -> TrackerImportStatus.ON_HOLD to Anilist.ON_HOLD
        "DROPPED" -> TrackerImportStatus.DROPPED to Anilist.DROPPED
        "REPEATING" -> TrackerImportStatus.REREADING to Anilist.REREADING
        else -> TrackerImportStatus.PLAN_TO_READ to Anilist.PLAN_TO_READ
    }

    private fun mapMalStatus(status: String, isRereading: Boolean): Pair<TrackerImportStatus, Long> {
        if (isRereading) return TrackerImportStatus.REREADING to MyAnimeList.REREADING
        return when (status) {
            "reading" -> TrackerImportStatus.READING to MyAnimeList.READING
            "completed" -> TrackerImportStatus.COMPLETED to MyAnimeList.COMPLETED
            "on_hold" -> TrackerImportStatus.ON_HOLD to MyAnimeList.ON_HOLD
            "dropped" -> TrackerImportStatus.DROPPED to MyAnimeList.DROPPED
            "plan_to_read" -> TrackerImportStatus.PLAN_TO_READ to MyAnimeList.PLAN_TO_READ
            else -> TrackerImportStatus.PLAN_TO_READ to MyAnimeList.PLAN_TO_READ
        }
    }

    data class KitsuPageParseResult(
        val entries: List<TrackerRemoteListEntry>,
        val nextUrl: String?,
    )

    fun parseKitsuLibraryPage(
        responseBody: String,
        trackerId: Long,
    ): KitsuPageParseResult {
        val root = runCatching { json.parseToJsonElement(responseBody).jsonObject }.getOrNull()
            ?: return KitsuPageParseResult(emptyList(), nextUrl = null)
        val data = root["data"] as? JsonArray ?: return KitsuPageParseResult(emptyList(), nextUrl = null)
        val included = root["included"] as? JsonArray
        val mangaById = HashMap<String, JsonObject>()
        included?.forEach { elem ->
            val obj = elem as? JsonObject ?: return@forEach
            if (obj["type"]?.jsonPrimitive?.contentOrNull == "manga") {
                val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                mangaById[id] = obj
            }
        }
        val nextUrl = root["links"]?.jsonObject?.get("next")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val entries = data.mapNotNull { elem ->
            val item = elem as? JsonObject ?: return@mapNotNull null
            val attrs = item["attributes"] as? JsonObject ?: return@mapNotNull null
            val relMangaId = item["relationships"]?.jsonObject
                ?.get("manga")?.jsonObject
                ?.get("data")?.jsonObject
                ?.get("id")?.jsonPrimitive?.contentOrNull
                ?: return@mapNotNull null
            val mangaObj = mangaById[relMangaId] ?: return@mapNotNull null
            val mAttrs = mangaObj["attributes"] as? JsonObject ?: return@mapNotNull null
            val subtype = mAttrs["subtype"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
            if (subtype == "novel") return@mapNotNull null

            val titlesObj = mAttrs["titles"] as? JsonObject
            val canonical = mAttrs["canonicalTitle"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            val en = titlesObj?.get("en")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            val enJp = titlesObj?.get("en_jp")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            val primaryTitle = canonical ?: en ?: enJp ?: return@mapNotNull null
            val altTitles = listOfNotNull(en, enJp, canonical)
                .filterNot { it.equals(primaryTitle, ignoreCase = true) }
                .distinct()

            val remoteId = relMangaId.toLongOrNull() ?: return@mapNotNull null
            val statusStr = attrs["status"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
            val (importStatus, rawStatus) = mapKitsuStatus(statusStr)
            val poster = mAttrs["posterImage"] as? JsonObject
            val coverUrl = poster?.get("large")?.jsonPrimitive?.contentOrNull
                ?: poster?.get("medium")?.jsonPrimitive?.contentOrNull
                ?: poster?.get("original")?.jsonPrimitive?.contentOrNull
            val slug = mAttrs["slug"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

            TrackerRemoteListEntry(
                trackerId = trackerId,
                remoteId = remoteId,
                libraryId = item["id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull(),
                title = primaryTitle,
                altTitles = altTitles,
                coverUrl = coverUrl,
                trackingUrl = slug?.let { "https://kitsu.app/manga/$it" } ?: "https://kitsu.app/manga/$remoteId",
                status = importStatus,
                rawTrackerStatus = rawStatus,
                lastChapterRead = attrs["progress"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                totalChapters = mAttrs["chapterCount"]?.jsonPrimitive?.longOrNull ?: 0L,
                score = attrs["ratingTwenty"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                isAdult = mAttrs["nsfw"]?.jsonPrimitive?.booleanOrNull == true,
            )
        }
        return KitsuPageParseResult(entries = entries, nextUrl = nextUrl)
    }

    data class MangaUpdatesPageParseResult(
        val entries: List<TrackerRemoteListEntry>,
        val totalHits: Int,
    )

    fun parseMangaUpdatesListPage(
        responseBody: String,
        trackerId: Long,
        listId: Long,
    ): MangaUpdatesPageParseResult {
        val root = runCatching { json.parseToJsonElement(responseBody).jsonObject }.getOrNull()
            ?: return MangaUpdatesPageParseResult(emptyList(), totalHits = 0)
        val totalHits = root["total_hits"]?.jsonPrimitive?.longOrNull?.toInt() ?: 0
        val results = root["results"] as? JsonArray
            ?: return MangaUpdatesPageParseResult(emptyList(), totalHits = totalHits)
        val (importStatus, rawStatus) = mapMangaUpdatesListId(listId)

        val entries = results.mapNotNull { elem ->
            val wrapper = elem as? JsonObject ?: return@mapNotNull null
            val record = (wrapper["record"] as? JsonObject) ?: wrapper
            val series = record["series"] as? JsonObject ?: return@mapNotNull null
            val remoteId = series["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            val title = series["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val statusObj = record["status"] as? JsonObject
            val chapter = statusObj?.get("chapter")?.jsonPrimitive?.doubleOrNull ?: 0.0
            val url = series["url"]?.jsonPrimitive?.contentOrNull
                ?: "https://www.mangaupdates.com/series.html?id=$remoteId"

            TrackerRemoteListEntry(
                trackerId = trackerId,
                remoteId = remoteId,
                title = title,
                trackingUrl = url,
                status = importStatus,
                rawTrackerStatus = rawStatus,
                lastChapterRead = chapter,
            )
        }
        return MangaUpdatesPageParseResult(entries = entries, totalHits = totalHits)
    }

    data class MangaBakaPageParseResult(
        val entries: List<TrackerRemoteListEntry>,
        val hasNextPage: Boolean,
    )

    fun parseMangaBakaLibraryPage(
        responseBody: String,
        trackerId: Long,
    ): MangaBakaPageParseResult {
        val root = runCatching { json.parseToJsonElement(responseBody).jsonObject }.getOrNull()
            ?: return MangaBakaPageParseResult(emptyList(), hasNextPage = false)
        val data = root["data"] as? JsonArray ?: return MangaBakaPageParseResult(emptyList(), hasNextPage = false)
        val pagination = root["pagination"] as? JsonObject
        val hasNext = pagination?.get("next")?.jsonPrimitive?.contentOrNull != null ||
            pagination?.get("has_next")?.jsonPrimitive?.booleanOrNull == true ||
            (
                (pagination?.get("page")?.jsonPrimitive?.longOrNull ?: 1L) <
                    (pagination?.get("pages")?.jsonPrimitive?.longOrNull ?: 1L)
                )

        val entries = data.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val series = (obj["Series"] as? JsonObject) ?: (obj["series"] as? JsonObject)
            val remoteId = obj["series_id"]?.jsonPrimitive?.longOrNull
                ?: series?.get("id")?.jsonPrimitive?.longOrNull
                ?: return@mapNotNull null
            val title = series?.get("title")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: series?.get("romanized_title")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: obj["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val romanized = series?.get("romanized_title")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            val nativeTitle = series?.get("native_title")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            val altTitles = listOfNotNull(romanized, nativeTitle)
                .filterNot { it.equals(title, ignoreCase = true) }
                .distinct()
            val stateStr = obj["state"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
            val (importStatus, rawStatus) = mapMangaBakaState(stateStr)
            val coverObj = series?.get("cover") as? JsonObject
            val coverUrl = coverObj?.get("x250")?.jsonObject?.get("x2")?.jsonPrimitive?.contentOrNull
                ?: coverObj?.get("raw")?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull

            TrackerRemoteListEntry(
                trackerId = trackerId,
                remoteId = remoteId,
                title = title,
                altTitles = altTitles,
                coverUrl = coverUrl,
                trackingUrl = "https://mangabaka.org/$remoteId",
                status = importStatus,
                rawTrackerStatus = rawStatus,
                lastChapterRead = obj["progress_chapter"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                totalChapters = series?.get("total_chapters")?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L,
                score = obj["rating"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                isAdult = series?.get("content_rating")?.jsonPrimitive?.contentOrNull?.lowercase() in
                    setOf("erotica", "pornographic"),
            )
        }
        return MangaBakaPageParseResult(entries = entries, hasNextPage = hasNext)
    }

    private fun mapKitsuStatus(status: String): Pair<TrackerImportStatus, Long> = when (status) {
        "current" -> TrackerImportStatus.READING to eu.kanade.tachiyomi.data.track.kitsu.Kitsu.READING
        "completed" -> TrackerImportStatus.COMPLETED to eu.kanade.tachiyomi.data.track.kitsu.Kitsu.COMPLETED
        "on_hold" -> TrackerImportStatus.ON_HOLD to eu.kanade.tachiyomi.data.track.kitsu.Kitsu.ON_HOLD
        "dropped" -> TrackerImportStatus.DROPPED to eu.kanade.tachiyomi.data.track.kitsu.Kitsu.DROPPED
        else -> TrackerImportStatus.PLAN_TO_READ to eu.kanade.tachiyomi.data.track.kitsu.Kitsu.PLAN_TO_READ
    }

    private fun mapMangaUpdatesListId(listId: Long): Pair<TrackerImportStatus, Long> = when (listId) {
        eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdates.READING_LIST ->
            TrackerImportStatus.READING to eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdates.READING_LIST
        eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdates.COMPLETE_LIST ->
            TrackerImportStatus.COMPLETED to eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdates.COMPLETE_LIST
        eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdates.ON_HOLD_LIST ->
            TrackerImportStatus.ON_HOLD to eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdates.ON_HOLD_LIST
        eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdates.UNFINISHED_LIST ->
            TrackerImportStatus.DROPPED to eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdates.UNFINISHED_LIST
        else -> TrackerImportStatus.PLAN_TO_READ to eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdates.WISH_LIST
    }

    private fun mapMangaBakaState(state: String): Pair<TrackerImportStatus, Long> = when (state) {
        "reading" -> TrackerImportStatus.READING to eu.kanade.tachiyomi.data.track.mangabaka.MangaBaka.READING
        "completed" -> TrackerImportStatus.COMPLETED to eu.kanade.tachiyomi.data.track.mangabaka.MangaBaka.COMPLETED
        "paused" -> TrackerImportStatus.ON_HOLD to eu.kanade.tachiyomi.data.track.mangabaka.MangaBaka.PAUSED
        "dropped" -> TrackerImportStatus.DROPPED to eu.kanade.tachiyomi.data.track.mangabaka.MangaBaka.DROPPED
        "rereading" -> TrackerImportStatus.REREADING to eu.kanade.tachiyomi.data.track.mangabaka.MangaBaka.REREADING
        "considering" ->
            TrackerImportStatus.PLAN_TO_READ to eu.kanade.tachiyomi.data.track.mangabaka.MangaBaka.CONSIDERING
        else -> TrackerImportStatus.PLAN_TO_READ to eu.kanade.tachiyomi.data.track.mangabaka.MangaBaka.PLAN_TO_READ
    }
}
