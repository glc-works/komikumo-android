package mihon.feature.social

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate

/**
 * Built-in virtual read-only catalog source so shared MSync Lists can be imported
 * directly into a user's Library with covers, descriptions, and tags without
 * requiring any third-party extension to be installed first.
 */
@Inject
@SingleIn(AppScope::class)
class MsyncCatalogSource : Source {

    override val id: Long = ID

    override val name: String = NAME

    override val language: String = "mul"

    override val supportsLatest: Boolean = false

    override suspend fun getPopularManga(page: Int): MangasPage = MangasPage(emptyList(), false)

    override suspend fun getLatestUpdates(page: Int): MangasPage = MangasPage(emptyList(), false)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
        MangasPage(emptyList(), false)

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = SMangaUpdate(manga, emptyList(), null)

    override suspend fun getPageList(chapter: SChapter): List<Page> = emptyList()

    override fun toString(): String = name

    companion object {
        const val ID: Long = 777_000_001L
        const val NAME: String = "Komikumo Catalog"
    }
}
