package eu.kanade.presentation.history

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import kotlinx.datetime.LocalDate
import org.junit.jupiter.api.Test
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.manga.model.MangaCover
import kotlin.time.Instant

class HistoryScreenTest {

    private fun historyItem(id: Long, title: String = "Manga $id"): HistoryUiModel.Item {
        return HistoryUiModel.Item(
            HistoryWithRelations(
                id = id,
                chapterId = id * 10,
                mangaId = id * 100,
                title = title,
                chapterNumber = 1.0,
                readAt = Instant.fromEpochMilliseconds(1_700_000_000_000L + id),
                readDuration = 10_000L,
                coverData = MangaCover(
                    mangaId = id * 100,
                    sourceId = 1L,
                    isMangaFavorite = true,
                    url = null,
                    lastModified = null,
                ),
            ),
        )
    }

    @Test
    fun `returns original list when no hero item is shown`() {
        val today = HistoryUiModel.Header(LocalDate(2026, 12, 18))
        val first = historyItem(1L)
        val input = listOf(today, first)

        historyWithoutHeroItem(input, heroHistoryId = null) shouldContainExactly input
    }

    @Test
    fun `removes hero item and prunes orphaned date header`() {
        val today = HistoryUiModel.Header(LocalDate(2026, 12, 18))
        val yesterday = HistoryUiModel.Header(LocalDate(2026, 12, 17))
        val first = historyItem(1L)
        val second = historyItem(2L)

        val result = historyWithoutHeroItem(
            history = listOf(today, first, yesterday, second),
            heroHistoryId = first.item.id,
        )

        result shouldContainExactly listOf(yesterday, second)
    }

    @Test
    fun `keeps date header when other items remain on the same date`() {
        val today = HistoryUiModel.Header(LocalDate(2026, 12, 18))
        val first = historyItem(1L)
        val second = historyItem(2L)

        val result = historyWithoutHeroItem(
            history = listOf(today, first, second),
            heroHistoryId = first.item.id,
        )

        result shouldContainExactly listOf(today, second)
    }

    @Test
    fun `returns empty list when hero item is the only entry`() {
        val today = HistoryUiModel.Header(LocalDate(2026, 12, 18))
        val only = historyItem(1L)

        val result = historyWithoutHeroItem(
            history = listOf(today, only),
            heroHistoryId = only.item.id,
        )

        result.shouldBeEmpty()
    }
}
