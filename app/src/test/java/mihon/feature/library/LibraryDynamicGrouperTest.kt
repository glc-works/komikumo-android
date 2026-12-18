package mihon.feature.library

import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.ui.library.LibraryItem
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.maps.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.track.model.Track

class LibraryDynamicGrouperTest {

    private fun item(
        id: Long,
        sourceName: String = "mangadex",
        status: Long = SManga.ONGOING.toLong(),
        unread: Long = 1L,
        genres: List<String> = emptyList(),
        categories: List<Long> = listOf(0L),
    ): LibraryItem {
        val manga = Manga.create().copy(
            id = id,
            title = "Title $id",
            status = tachiyomi.domain.manga.model.MangaStatus.fromCode(status.toInt()),
            genre = genres,
        )
        return LibraryItem(
            libraryManga = LibraryManga(
                manga = manga,
                categories = categories,
                totalChapters = 10L,
                readCount = 10L - unread,
                bookmarkCount = 0L,
                latestUpload = null,
                chapterFetchedAt = null,
                lastRead = null,
            ),
            downloadCount = 0,
            unreadCount = unread,
            isLocal = false,
            sourceName = sourceName,
            sourceLanguage = "en",
            badges = LibraryItem.Badges(0, unread, false, ""),
        )
    }

    @Test
    fun `groups dynamically by source, unread, tracking, and status`() {
        val items = listOf(
            item(1L, sourceName = "mangadex", status = SManga.ONGOING.toLong(), unread = 3L, genres = listOf("Action")),
            item(
                2L,
                sourceName = "asura",
                status = SManga.COMPLETED.toLong(),
                unread = 0L,
                genres = listOf("Action", "Fantasy"),
            ),
            item(3L, sourceName = "mangadex", status = SManga.ONGOING.toLong(), unread = 0L),
        )
        val tracks = mapOf(
            1L to listOf(
                Track(
                    id = 1L,
                    mangaId = 1L,
                    trackerId = 1L,
                    remoteId = 10L,
                    libraryId = null,
                    title = "Title 1",
                    lastChapterRead = 5.0,
                    totalChapters = 10L,
                    status = 1L,
                    score = 0.0,
                    remoteUrl = "",
                    startDate = null,
                    finishDate = null,
                    private = false,
                ),
            ),
        )

        val bySource = LibraryDynamicGrouper.group(items, LibraryGroupMode.BY_SOURCE, emptyList(), false, tracks, 0L)
        bySource.keys.map { it.name } shouldContainExactly listOf("Asura", "Mangadex")
        bySource.values.elementAt(1) shouldContainExactly listOf(1L, 3L)

        val byUnread = LibraryDynamicGrouper.group(items, LibraryGroupMode.BY_UNREAD, emptyList(), false, tracks, 0L)
        byUnread shouldHaveSize 2
        byUnread.keys.map { it.name } shouldContainExactly listOf("Unread", "Caught up")

        val byTracking = LibraryDynamicGrouper.group(
            items,
            LibraryGroupMode.BY_TRACKING,
            emptyList(),
            false,
            tracks,
            0L,
        )
        byTracking.keys.map { it.name } shouldContainExactly listOf("Tracked", "Untracked")
        byTracking.values.first() shouldContainExactly listOf(1L)

        val byStatus = LibraryDynamicGrouper.group(items, LibraryGroupMode.BY_STATUS, emptyList(), false, tracks, 0L)
        byStatus.keys.map { it.name } shouldContainExactly listOf("Ongoing", "Completed")
    }

    @Test
    fun `NsfwClassifier detects adult genres and NSFW source flag`() {
        NsfwClassifier.isNsfw(sourceIsNsfw = true, genres = emptyList()) shouldBe true
        NsfwClassifier.isNsfw(sourceIsNsfw = false, genres = listOf("Action", "Smut")) shouldBe true
        NsfwClassifier.isNsfw(sourceIsNsfw = false, genres = listOf("Action", "Comedy")) shouldBe false
    }
}
