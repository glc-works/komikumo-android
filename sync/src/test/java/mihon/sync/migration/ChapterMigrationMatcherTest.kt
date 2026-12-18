package mihon.sync.migration

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

class ChapterMigrationMatcherTest {

    private fun chapter(
        id: Long,
        name: String,
        number: Double = -1.0,
        read: Boolean = false,
        lastPageRead: Int = 0,
        bookmark: Boolean = false,
        scanlator: String? = null,
    ) = Chapter.create().copy(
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
        lastPageRead = lastPageRead,
        bookmark = bookmark,
        scanlators = listOfNotNull(scanlator?.takeIf { it.isNotBlank() }),
    )

    @Test
    fun `matches recognized chapter numbers and preserves mid-chapter lastPageRead and scanlator preference`() {
        val prev = listOf(
            chapter(1, "Chapter 1", number = 1.0, read = true),
            chapter(2, "Chapter 2", number = 2.0, read = false, lastPageRead = 14, scanlator = "GroupA"),
            chapter(3, "Chapter 2", number = 2.0, read = false, lastPageRead = 0, scanlator = "GroupB"),
        )
        val target = listOf(
            chapter(10, "Ch. 1", number = 1.0),
            chapter(11, "Ch. 2", number = 2.0, scanlator = "GroupA"),
            chapter(12, "Ch. 3", number = 3.0),
        )

        val matches = ChapterMigrationMatcher.matchChapters(prev, target)
        matches[0].source?.id shouldBe 1L
        matches[0].markReadFromMax shouldBe true
        matches[1].source?.id shouldBe 2L
        matches[1].source?.lastPageRead shouldBe 14
        matches[1].markReadFromMax shouldBe false
        matches[2].source shouldBe null
    }

    @Test
    fun `falls back to normalized title matching for unnumbered specials and prologues`() {
        val prev = listOf(
            chapter(1, "Prologue: The Beginning", number = -1.0, read = true, bookmark = true),
            chapter(2, "Ch. Extra - Beach Episode!", number = -1.0, read = false, lastPageRead = 9),
        )
        val target = listOf(
            chapter(10, "prologue - the beginning", number = -1.0),
            chapter(11, "Extra: Beach Episode", number = -1.0),
        )

        val matches = ChapterMigrationMatcher.matchChapters(prev, target)
        matches[0].source?.id shouldBe 1L
        matches[0].source?.bookmark shouldBe true
        matches[1].source?.id shouldBe 2L
        matches[1].source?.lastPageRead shouldBe 9
    }

    @Test
    fun `matches single-chapter oneshots even when titles differ`() {
        val prev = listOf(chapter(1, "Oneshot", number = -1.0, read = false, lastPageRead = 21))
        val target = listOf(chapter(10, "Special Story (Full)", number = -1.0))

        val matches = ChapterMigrationMatcher.matchChapters(prev, target)
        matches.single().source?.id shouldBe 1L
        matches.single().source?.lastPageRead shouldBe 21
    }
}
