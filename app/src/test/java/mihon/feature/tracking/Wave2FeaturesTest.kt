package mihon.feature.tracking

import eu.kanade.tachiyomi.data.track.kitsu.Kitsu
import eu.kanade.tachiyomi.data.track.mangabaka.MangaBaka
import eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdates
import mihon.feature.library.LibraryUpdateDiagnosticsStore
import mihon.feature.library.LibraryUpdateRunRecorder
import mihon.feature.library.UpdateFailureCategory
import mihon.feature.library.analyzeMissingLibrarySources
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga
import tachiyomi.source.local.LocalSource

class Wave2FeaturesTest {

    @Test
    fun `parses Kitsu edge library page and skips novels`() {
        val payload = """
            {
              "data": [
                {
                  "id": "9001",
                  "attributes": { "status": "current", "progress": 42, "ratingTwenty": 18 },
                  "relationships": { "manga": { "data": { "id": "101" } } }
                },
                {
                  "id": "9002",
                  "attributes": { "status": "completed", "progress": 10 },
                  "relationships": { "manga": { "data": { "id": "102" } } }
                }
              ],
              "included": [
                {
                  "id": "101",
                  "type": "manga",
                  "attributes": {
                    "canonicalTitle": "Solo Leveling",
                    "slug": "solo-leveling",
                    "subtype": "manhwa",
                    "chapterCount": 179,
                    "nsfw": false,
                    "titles": { "en": "Solo Leveling", "en_jp": "Ore dake Level Up na Ken" },
                    "posterImage": { "large": "https://cdn.kitsu.app/solo.jpg" }
                  }
                },
                {
                  "id": "102",
                  "type": "manga",
                  "attributes": {
                    "canonicalTitle": "Some Light Novel",
                    "subtype": "novel"
                  }
                }
              ],
              "links": { "next": "https://kitsu.app/api/edge/library-entries?page[offset]=50" }
            }
        """.trimIndent()

        val result = TrackerListParsers.parseKitsuLibraryPage(payload, trackerId = 3L)
        assertEquals(1, result.entries.size)
        assertEquals("https://kitsu.app/api/edge/library-entries?page[offset]=50", result.nextUrl)
        val entry = result.entries.first()
        assertEquals(101L, entry.remoteId)
        assertEquals(9001L, entry.libraryId)
        assertEquals("Solo Leveling", entry.title)
        assertEquals(TrackerImportStatus.READING, entry.status)
        assertEquals(Kitsu.READING, entry.rawTrackerStatus)
        assertEquals(42.0, entry.lastChapterRead)
        assertEquals(18.0, entry.score)
    }

    @Test
    fun `parses MangaUpdates list search page`() {
        val payload = """
            {
              "total_hits": 1,
              "results": [
                {
                  "record": {
                    "series": {
                      "id": 55501,
                      "title": "Vagabond",
                      "url": "https://www.mangaupdates.com/series/abc/vagabond"
                    },
                    "status": { "chapter": 327 }
                  }
                }
              ]
            }
        """.trimIndent()

        val result = TrackerListParsers.parseMangaUpdatesListPage(
            responseBody = payload,
            trackerId = 7L,
            listId = MangaUpdates.ON_HOLD_LIST,
        )
        assertEquals(1, result.totalHits)
        assertEquals(1, result.entries.size)
        val entry = result.entries.first()
        assertEquals(55501L, entry.remoteId)
        assertEquals("Vagabond", entry.title)
        assertEquals(TrackerImportStatus.ON_HOLD, entry.status)
        assertEquals(MangaUpdates.ON_HOLD_LIST, entry.rawTrackerStatus)
        assertEquals(327.0, entry.lastChapterRead)
    }

    @Test
    fun `parses MangaBaka library page`() {
        val payload = """
            {
              "data": [
                {
                  "series_id": 777,
                  "state": "rereading",
                  "progress_chapter": 12.5,
                  "rating": 90,
                  "Series": {
                    "id": 777,
                    "title": "Frieren",
                    "romanized_title": "Sousou no Frieren",
                    "total_chapters": "130",
                    "content_rating": "safe"
                  }
                }
              ],
              "pagination": { "page": 1, "pages": 2 }
            }
        """.trimIndent()

        val result = TrackerListParsers.parseMangaBakaLibraryPage(payload, trackerId = 11L)
        assertTrue(result.hasNextPage)
        assertEquals(1, result.entries.size)
        val entry = result.entries.first()
        assertEquals(777L, entry.remoteId)
        assertEquals("Frieren", entry.title)
        assertEquals(TrackerImportStatus.REREADING, entry.status)
        assertEquals(MangaBaka.REREADING, entry.rawTrackerStatus)
        assertEquals(12.5, entry.lastChapterRead)
        assertEquals(130L, entry.totalChapters)
        assertFalse(entry.isAdult)
    }

    @Test
    fun `tracks persistent dead source streaks across runs and resets on success`() {
        val store = LibraryUpdateDiagnosticsStore()
        repeat(2) {
            val rec = LibraryUpdateRunRecorder()
            rec.recordFailure(10L, "DeadSrc", mangaId = 42L, category = UpdateFailureCategory.NO_CHAPTERS)
            store.publish(rec.buildSummary())
        }
        assertTrue(store.deadMangaIds.value.isEmpty())
        assertEquals(2, store.failureStreakFor(42L))

        val third = LibraryUpdateRunRecorder()
        third.recordFailure(10L, "DeadSrc", mangaId = 42L, category = UpdateFailureCategory.NO_CHAPTERS)
        store.publish(third.buildSummary())
        assertEquals(listOf(42L), store.deadMangaIds.value)

        val recovery = LibraryUpdateRunRecorder()
        recovery.recordSuccess(10L, "DeadSrc", hasNewChapters = false, mangaId = 42L)
        store.publish(recovery.buildSummary())
        assertTrue(store.deadMangaIds.value.isEmpty())
        assertEquals(0, store.failureStreakFor(42L))
    }

    @Test
    fun `analyzes missing sources excluding local and installed sources`() {
        val mangas = listOf(
            Manga.create().copy(id = 1L, source = LocalSource.ID, title = "Local CBZ"),
            Manga.create().copy(id = 2L, source = 100L, title = "Installed Manga"),
            Manga.create().copy(id = 3L, source = 200L, title = "Missing A1"),
            Manga.create().copy(id = 4L, source = 200L, title = "Missing A2"),
            Manga.create().copy(id = 5L, source = 300L, title = "Missing B1"),
        )
        val report = analyzeMissingLibrarySources(
            libraryManga = mangas,
            isSourceInstalled = { it == 100L },
            resolveSourceName = { id -> if (id == 200L) "MangaDex" else "" },
        )
        assertEquals(3, report.totalMissingManga)
        assertEquals(2, report.groups.size)
        assertEquals("MangaDex", report.groups[0].sourceName)
        assertEquals(listOf(3L, 4L), report.groups[0].mangaIds)
        assertEquals("Source #300", report.groups[1].sourceName)
    }
}
