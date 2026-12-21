package mihon.feature.stats

import eu.kanade.presentation.more.stats.StatsScreenState
import eu.kanade.presentation.more.stats.data.StatsData
import mihon.feature.discovery.GenreAffinity
import mihon.feature.discovery.ReadingActivityStats
import mihon.feature.discovery.ReadingInsights
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReadingWrappedFormatterTest {

    @Test
    fun `formatDuration renders hours and minutes cleanly`() {
        assertNull(ReadingWrappedFormatter.formatDuration(30_000L))
        assertEquals("45m", ReadingWrappedFormatter.formatDuration(45 * 60_000L))
        assertEquals("2h", ReadingWrappedFormatter.formatDuration(120 * 60_000L))
        assertEquals("3h 15m", ReadingWrappedFormatter.formatDuration((3 * 60 + 15) * 60_000L))
    }

    @Test
    fun `format builds concise shareable wrapped card with streak, genres, and score`() {
        val state = StatsScreenState.Success(
            overview = StatsData.Overview(
                libraryMangaCount = 128,
                completedMangaCount = 34,
                totalReadDuration = (14 * 60 + 20) * 60_000L,
            ),
            titles = StatsData.Titles(
                globalUpdateItemCount = 80,
                startedMangaCount = 90,
                localMangaCount = 2,
            ),
            chapters = StatsData.Chapters(
                totalChapterCount = 6500,
                readChapterCount = 2410,
                downloadCount = 120,
            ),
            trackers = StatsData.Trackers(
                trackedTitleCount = 60,
                meanScore = 8.45,
                trackerCount = 2,
            ),
            insights = ReadingInsights(
                topGenres = listOf(
                    GenreAffinity("action", "Action", 50, 800, 10.0, 0.4f, "Action"),
                    GenreAffinity("fantasy", "Fantasy", 40, 620, 8.0, 0.3f, "Fantasy"),
                ),
                activity = ReadingActivityStats(
                    currentStreakDays = 9,
                    longestStreakDays = 21,
                    chaptersLast14Days = 84,
                ),
            ),
        )

        val card = ReadingWrappedFormatter.format(state)
        assertTrue(card.contains("Reading Wrapped · Komikumo"))
        assertTrue(card.contains("128 titles (34 completed)"))
        assertTrue(card.contains("Chapters read: 2410"))
        assertTrue(card.contains("Reading time: 14h 20m"))
        assertTrue(card.contains("Streak: 9d current · 21d best"))
        assertTrue(card.contains("Last 14 days: 84 chapters"))
        assertTrue(card.contains("Mean score: 8.5 / 10"))
        assertTrue(card.contains("Top genres: Action, Fantasy"))
        assertTrue(card.contains("msync.glcode.id"))
    }

    @Test
    fun `format omits NaN mean score and empty sections`() {
        val state = StatsScreenState.Success(
            overview = StatsData.Overview(10, 0, 0L),
            titles = StatsData.Titles(0, 0, 0),
            chapters = StatsData.Chapters(50, 5, 0),
            trackers = StatsData.Trackers(0, Double.NaN, 0),
        )

        val card = ReadingWrappedFormatter.format(state)
        assertFalse(card.contains("Mean score"))
        assertFalse(card.contains("Reading time"))
        assertFalse(card.contains("Top genres"))
    }
}
