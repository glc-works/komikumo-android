package eu.kanade.presentation.manga.components

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MangaCommunitySectionTest {

    @Test
    fun `formatChapterNumber drops trailing zero for whole chapters`() {
        formatChapterNumber(12.0) shouldBe "12"
        formatChapterNumber(12.5) shouldBe "12.5"
        formatChapterNumber(0.0) shouldBe "0"
    }

    @Test
    fun `authorInitial extracts uppercased initial ignoring leading at sign and spaces`() {
        authorInitial("dexa") shouldBe "D"
        authorInitial("@alice") shouldBe "A"
        authorInitial("  @9tails ") shouldBe "9"
        authorInitial("   ") shouldBe "?"
        authorInitial("@@@") shouldBe "?"
    }

    @Test
    fun `formatRelativeCommentTime formats X-style relative timestamps`() {
        val now = 1_700_000_000_000L
        formatRelativeCommentTime(0L, now) shouldBe null
        formatRelativeCommentTime(-5L, now) shouldBe null
        formatRelativeCommentTime(now - 10_000L, now) shouldBe "now"
        formatRelativeCommentTime(now + 10_000L, now) shouldBe "now"
        formatRelativeCommentTime(now - 5 * 60_000L, now) shouldBe "5m"
        formatRelativeCommentTime(now - 3 * 3_600_000L, now) shouldBe "3h"
        formatRelativeCommentTime(now - 4 * 86_400_000L, now) shouldBe "4d"
        formatRelativeCommentTime(now - 2 * 604_800_000L, now) shouldBe "2w"
        formatRelativeCommentTime(now - 400 * 86_400_000L, now) shouldBe "1y"
    }

    @Test
    fun `sanitizeChapterInput rejects non-numeric and multi-dot inputs`() {
        sanitizeChapterInput("") shouldBe ""
        sanitizeChapterInput("42") shouldBe "42"
        sanitizeChapterInput("42.5") shouldBe "42.5"
        sanitizeChapterInput("42.5.1") shouldBe null
        sanitizeChapterInput("12a") shouldBe null
        sanitizeChapterInput("123456789") shouldBe null
    }
}
