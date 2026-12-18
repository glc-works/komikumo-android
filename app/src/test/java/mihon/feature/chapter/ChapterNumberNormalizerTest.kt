package mihon.feature.chapter

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

class ChapterNumberNormalizerTest {

    @Test
    fun `parses volume and decimal comma in Indonesian and English chapter names`() {
        val parsed = ChapterNumberNormalizer.parse("Vol. 3 Bab 12,5 - Pertarungan")
        assertEquals(3, parsed.volume)
        assertEquals(12.5, parsed.number)
        assertFalse(parsed.isExtra)
        assertEquals(ChapterKind.MAIN, parsed.kind)
    }

    @Test
    fun `keeps Extra, Omake, Prologue, and Afterword distinct from Chapter 0`() {
        val ch0 = ChapterNumberNormalizer.parse("Chapter 0", sourceChapterNumber = 0.0)
        val prologue = ChapterNumberNormalizer.parse("Prologue: Beginning", sourceChapterNumber = 0.0)
        val extra = ChapterNumberNormalizer.parse("Extra: Beach Episode", sourceChapterNumber = 0.0)
        val omake = ChapterNumberNormalizer.parse("Omake", sourceChapterNumber = -1.0)
        val afterword = ChapterNumberNormalizer.parse("Afterword", sourceChapterNumber = 0.0)

        assertEquals(0.0, ch0.number)
        assertFalse(ch0.isExtra)

        assertNull(prologue.number)
        assertEquals(ChapterKind.PROLOGUE, prologue.kind)
        assertTrue(prologue < ch0)

        assertNull(extra.number)
        assertTrue(extra.isExtra)
        assertTrue(extra > ch0)

        assertNull(omake.number)
        assertTrue(omake.isExtra)
        assertNotEquals(ch0.dedupKey(), omake.dedupKey())

        assertNull(afterword.number)
        assertTrue(afterword > extra)
    }

    @Test
    fun `sorts numbered extras right after their parent main chapter`() {
        val ch12 = ChapterNumberNormalizer.parse("Ch. 12")
        val ch12Extra = ChapterNumberNormalizer.parse("Ch. 12 Extra")
        val ch13 = ChapterNumberNormalizer.parse("Ch. 13")

        val sorted = listOf(ch13, ch12Extra, ch12).sorted()
        assertEquals(listOf(ch12, ch12Extra, ch13), sorted)
    }

    @Test
    fun `deduplicates duplicate chapters using preferred scanlator with graceful fallback`() {
        val ch1A = Chapter.create().copy(id = 1L, name = "Ch. 1", number = "1", scanlators = listOf("Group A"))
        val ch1B = Chapter.create().copy(id = 2L, name = "Chapter 1", number = "1", scanlators = listOf("Asura Scans"))
        val ch2OnlyA = Chapter.create().copy(id = 3L, name = "Ch. 2", number = "2", scanlators = listOf("Group A"))
        val extra1 = Chapter.create().copy(
            id = 4L,
            name = "Omake 1",
            number = Chapter.NAN,
            scanlators = listOf("Group A"),
        )
        val extra2 = Chapter.create().copy(
            id = 5L,
            name = "Afterword",
            number = Chapter.NAN,
            scanlators = listOf("Group B"),
        )

        val result = ScanlatorChapterDeduplicator.deduplicate(
            chapters = listOf(ch1A, ch1B, ch2OnlyA, extra1, extra2),
            preferredScanlators = listOf("Asura Scans"),
            enabled = true,
        )

        assertEquals(listOf(2L, 3L, 4L, 5L), result.map { it.id })

        val disabled = ScanlatorChapterDeduplicator.deduplicate(
            chapters = listOf(ch1A, ch1B, ch2OnlyA),
            preferredScanlators = listOf("Asura Scans"),
            enabled = false,
        )
        assertEquals(3, disabled.size)
    }

    @Test
    fun `short manga titles never strip letters inside chapter keywords like Extra`() {
        val main = ChapterNumberNormalizer.parse("Ch. 12", mangaTitle = "X")
        val extra = ChapterNumberNormalizer.parse("Ch. 12 Extra", mangaTitle = "X")
        assertFalse(main.isExtra)
        assertTrue(extra.isExtra)
        assertEquals(ChapterKind.EXTRA, extra.kind)
        assertNotEquals(main.dedupKey(), extra.dedupKey())
    }
}
