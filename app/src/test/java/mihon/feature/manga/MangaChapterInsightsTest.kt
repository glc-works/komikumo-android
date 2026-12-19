package mihon.feature.manga

import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.ui.manga.ChapterList
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import kotlin.time.Instant

class MangaChapterInsightsTest {

    private fun chapterItem(
        id: Long,
        number: Double,
        read: Boolean = false,
        dateUpload: Long = id * 1_000L,
    ): ChapterList.Item {
        return ChapterList.Item(
            chapter = Chapter.create().copy(
                id = id,
                mangaId = 1L,
                url = "/ch/$id",
                name = "Chapter ${number.toInt()}",
                number = number.toString(),
                read = read,
                dateUpload = Instant.fromEpochMilliseconds(dateUpload),
                sourceOrder = id,
            ),
            downloadState = Download.State.NOT_DOWNLOADED,
        )
    }

    @Test
    fun `applyQuickFilter UNREAD removes read items and orphaned missing separators`() {
        val items = listOf(
            chapterItem(1, 1.0, read = true),
            ChapterList.MissingCount("gap_1", 2),
            chapterItem(2, 4.0, read = false),
            chapterItem(3, 5.0, read = true),
            chapterItem(4, 6.0, read = false),
        )

        val unread = MangaChapterInsights.applyQuickFilter(items, ChapterQuickFilter.UNREAD)
        unread.map { (it as ChapterList.Item).id } shouldBe listOf(2L, 4L)
    }

    @Test
    fun `applyQuickFilter LATEST returns newest chapters first even when list is ascending`() {
        val ascending = (1..20).map { chapterItem(it.toLong(), it.toDouble()) }

        val latest = MangaChapterInsights.applyQuickFilter(ascending, ChapterQuickFilter.LATEST, latestLimit = 5)
        latest.map { (it as ChapterList.Item).chapter.chapterNumber } shouldBe listOf(20.0, 19.0, 18.0, 17.0, 16.0)
    }

    @Test
    fun `sliceChapterWindow does not collapse lists at or below threshold`() {
        val items = (1..15).map { chapterItem(it.toLong(), it.toDouble()) }

        val window = MangaChapterInsights.sliceChapterWindow(items, isExpanded = false)
        window.visibleItems shouldHaveSize 15
        window.totalChapterCount shouldBe 15
        window.hiddenChapterCount shouldBe 0
        window.canToggleExpand shouldBe false
    }

    @Test
    fun `sliceChapterWindow collapses long lists to top 10 and strips trailing MissingCount`() {
        val items = buildList {
            for (i in 1..25) {
                add(chapterItem(i.toLong(), i.toDouble()))
                if (i == 10) {
                    add(ChapterList.MissingCount("trailing_gap", 3))
                }
            }
        }

        val collapsed = MangaChapterInsights.sliceChapterWindow(items, isExpanded = false)
        collapsed.visibleItems.filterIsInstance<ChapterList.Item>() shouldHaveSize 10
        collapsed.visibleItems.last() shouldBe items[9]
        collapsed.totalChapterCount shouldBe 25
        collapsed.hiddenChapterCount shouldBe 15
        collapsed.canToggleExpand shouldBe true

        val expanded = MangaChapterInsights.sliceChapterWindow(items, isExpanded = true)
        expanded.visibleItems shouldBe items
        expanded.hiddenChapterCount shouldBe 0
        expanded.canToggleExpand shouldBe true
    }

    @Test
    fun `sliceChapterWindow respects forceExpanded during search or multi-select`() {
        val items = (1..30).map { chapterItem(it.toLong(), it.toDouble()) }

        val forced = MangaChapterInsights.sliceChapterWindow(
            items = items,
            isExpanded = false,
            forceExpanded = true,
        )
        forced.visibleItems shouldHaveSize 30
        forced.hiddenChapterCount shouldBe 0
        forced.canToggleExpand shouldBe false
    }
}
