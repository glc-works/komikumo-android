package mihon.feature.manga

import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.ui.manga.ChapterList
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import mihon.feature.reader.ReaderDisplayPresets
import mihon.feature.reader.ReaderEyeComfortPreset
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

class WaveAReaderAndMangaTest {

    private fun chapter(
        id: Long,
        number: Double,
        name: String = "Chapter ${number.toInt()}",
        read: Boolean = false,
        scanlator: String? = null,
    ): Chapter = Chapter.create().copy(
        id = id,
        mangaId = 1L,
        url = "/ch/$id",
        name = name,
        number = if (number < 0.0) {
            Chapter.NAN
        } else if (number % 1.0 == 0.0) {
            number.toLong().toString()
        } else {
            number.toString()
        },
        read = read,
        scanlators = listOfNotNull(scanlator?.takeIf { it.isNotBlank() }),
    )

    @Test
    fun `computeReadingProgress calculates read count, unread count, percent, and caught up`() {
        MangaChapterInsights.computeReadingProgress(emptyList()).apply {
            totalCount shouldBe 0
            readCount shouldBe 0
            unreadCount shouldBe 0
            percent shouldBe 0
            isCaughtUp shouldBe false
        }

        val partial = listOf(
            chapter(1, 1.0, read = true),
            chapter(2, 2.0, read = true),
            chapter(3, 3.0, read = false),
            chapter(4, 4.0, read = false),
            chapter(5, 5.0, read = false),
        )
        MangaChapterInsights.computeReadingProgress(partial).apply {
            totalCount shouldBe 5
            readCount shouldBe 2
            unreadCount shouldBe 3
            percent shouldBe 40
            isCaughtUp shouldBe false
        }

        val allRead = partial.map { it.copy(read = true) }
        MangaChapterInsights.computeReadingProgress(allRead).apply {
            readCount shouldBe 5
            unreadCount shouldBe 0
            percent shouldBe 100
            isCaughtUp shouldBe true
        }
    }

    @Test
    fun `filterChapterList preserves separators on blank query and ranks exact chapter number first`() {
        val ch10 = ChapterList.Item(
            chapter(10, 10.0, "Chapter 10: Awakening", scanlator = "Asura"),
            Download.State.NOT_DOWNLOADED,
        )
        val ch100 = ChapterList.Item(
            chapter(100, 100.0, "Chapter 100: Finale", scanlator = "Flame"),
            Download.State.NOT_DOWNLOADED,
        )
        val ch105 = ChapterList.Item(
            chapter(105, 105.0, "Chapter 105: Epilogue", scanlator = "Asura"),
            Download.State.NOT_DOWNLOADED,
        )
        val gap = ChapterList.MissingCount("10-100", 89)
        val items = listOf(ch105, ch100, gap, ch10)

        MangaChapterInsights.filterChapterList(items, "   ") shouldBe items

        val exact10 = MangaChapterInsights.filterChapterList(items, "ch 10")
            .filterIsInstance<ChapterList.Item>()
            .map { it.id }
        exact10.first() shouldBe 10L
        exact10 shouldContainExactly listOf(10L, 105L, 100L)

        val scanlatorQuery = MangaChapterInsights.filterChapterList(items, "flame")
            .filterIsInstance<ChapterList.Item>()
            .map { it.id }
        scanlatorQuery shouldContainExactly listOf(100L)
    }

    @Test
    fun `filterChapters supports hash prefix, decimal chapter, and title search for reader drawer`() {
        val chapters = listOf(
            chapter(1, 12.5, "Chapter 12.5 - Extra Side Story"),
            chapter(2, 12.0, "Chapter 12 - The Dungeon"),
            chapter(3, 120.0, "Chapter 120 - Return"),
        )

        MangaChapterInsights.filterChapters(chapters, "#12.5").map { it.id } shouldContainExactly listOf(1L)
        MangaChapterInsights.filterChapters(chapters, "dungeon").map { it.id } shouldContainExactly listOf(2L)
        MangaChapterInsights.filterChapters(chapters, "").map { it.id } shouldContainExactly listOf(1L, 2L, 3L)
    }

    @Test
    fun `toggleSingleScanlator focuses 1 scanlator, toggles back to all, and clears on null`() {
        val available = setOf("Asura", "Flame", "Reaper")

        val focusAsura = MangaChapterInsights.toggleSingleScanlator(available, emptySet(), "Asura")
        focusAsura shouldBe setOf("Flame", "Reaper")
        MangaChapterInsights.activeSingleScanlator(available, focusAsura) shouldBe "Asura"

        // Tapping Asura again resets to All (empty excluded set)
        val resetAll = MangaChapterInsights.toggleSingleScanlator(available, focusAsura, "Asura")
        resetAll shouldBe emptySet()
        MangaChapterInsights.activeSingleScanlator(available, resetAll) shouldBe null

        // Switching directly to Flame focuses Flame
        val focusFlame = MangaChapterInsights.toggleSingleScanlator(available, focusAsura, "Flame")
        focusFlame shouldBe setOf("Asura", "Reaper")
        MangaChapterInsights.activeSingleScanlator(available, focusFlame) shouldBe "Flame"

        // Tapping All chip (null) clears exclusions
        MangaChapterInsights.toggleSingleScanlator(available, focusFlame, null) shouldBe emptySet()
    }

    @Test
    fun `ReaderDisplayPresets detects presets and preserves RGB when adjusting intensity`() {
        ReaderDisplayPresets.detectPreset(colorFilterEnabled = false, colorFilterValue = 0x33F5D7A1) shouldBe
            ReaderEyeComfortPreset.OFF

        val warmArgb = ReaderDisplayPresets.buildColorArgb(ReaderEyeComfortPreset.WARM_PAPER)
        ReaderDisplayPresets.detectPreset(colorFilterEnabled = true, colorFilterValue = warmArgb) shouldBe
            ReaderEyeComfortPreset.WARM_PAPER
        ReaderDisplayPresets.extractIntensityPercent(warmArgb) shouldBe
            ReaderEyeComfortPreset.WARM_PAPER.defaultAlphaPercent

        val strongerWarm = ReaderDisplayPresets.withIntensityPercent(warmArgb, 55)
        ReaderDisplayPresets.detectPreset(colorFilterEnabled = true, colorFilterValue = strongerWarm) shouldBe
            ReaderEyeComfortPreset.WARM_PAPER
        ReaderDisplayPresets.extractIntensityPercent(strongerWarm) shouldBe 55

        val amberArgb = ReaderDisplayPresets.buildColorArgb(ReaderEyeComfortPreset.AMBER_NIGHT, 40)
        ReaderDisplayPresets.detectPreset(colorFilterEnabled = true, colorFilterValue = amberArgb) shouldBe
            ReaderEyeComfortPreset.AMBER_NIGHT

        val customArgb = 0x40123456
        ReaderDisplayPresets.detectPreset(colorFilterEnabled = true, colorFilterValue = customArgb) shouldBe
            ReaderEyeComfortPreset.CUSTOM
    }
}
