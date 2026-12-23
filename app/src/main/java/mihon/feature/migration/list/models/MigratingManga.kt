package mihon.feature.migration.list.models

import androidx.compose.runtime.Immutable
import tachiyomi.domain.manga.model.Manga

@Immutable
data class MigratingManga(
    val manga: Manga,
    val chapterCount: Int,
    val latestChapter: Double?,
    val source: String,
    val searchResult: SearchResult,
    val status: Status,
) {
    /** Confirmed, so the background migration takes care of it. */
    val isConfirmed: Boolean
        get() = status == Status.QUEUED || status == Status.MIGRATING

    enum class Status {
        IDLE,
        QUEUED,
        MIGRATING,
        FAILED,
    }

    sealed interface SearchResult {
        data object Searching : SearchResult
        data object NotFound : SearchResult
        data class Success(
            val manga: Manga,
            val chapterCount: Int,
            val latestChapter: Double?,
            val source: String,
        ) : SearchResult
    }
}
