package mihon.feature.migration.background

import kotlinx.serialization.Serializable

/**
 * Everything the background migration needs to carry on after the app was closed.
 */
@Serializable
data class MigrationSession(
    val entries: List<MigrationEntry> = emptyList(),
    val searches: Map<Long, MigrationSearch> = emptyMap(),
    val movedCount: Int = 0,
    val failedCount: Int = 0,
) {
    val searchingCount: Int
        get() = entries.count { it.state == MigrationEntry.State.SEARCHING }

    val pendingCount: Int
        get() = entries.count { it.isConfirmed }

    val matchedCount: Int
        get() = entries.count { it.state == MigrationEntry.State.MATCHED }

    val incompleteCount: Int
        get() = entries.count { it.state == MigrationEntry.State.NOT_FOUND && it.incomplete }

    operator fun get(mangaId: Long): MigrationEntry? = entries.find { it.mangaId == mangaId }

    /**
     * The next confirmed entry to migrate, one that was interrupted halfway first. Titles that are open in the reader
     * have to wait, as the migration would write over the progress it is saving.
     */
    fun nextToMigrate(openMangaIds: Set<Long>): MigrationEntry? = entries
        .filter { it.isConfirmed && it.mangaId !in openMangaIds && it.target?.mangaId !in openMangaIds }
        .minByOrNull { if (it.state == MigrationEntry.State.MIGRATING) 0 else 1 }

    fun hasWork(openMangaIds: Set<Long>): Boolean = searchingCount > 0 || nextToMigrate(openMangaIds) != null
}

@Serializable
data class MigrationEntry(
    val mangaId: Long,
    val profileId: String,
    val searchId: Long,
    val state: State = State.SEARCHING,
    val target: MigrationTarget? = null,
    /** Picked by hand, only its chapters are still missing. */
    val pickedMangaId: Long? = null,
    val replace: Boolean = true,
    val flags: Int = 0,
    /** Already migrated, only its downloads are still to be deleted. */
    val moved: Boolean = false,
    /** The last attempt to migrate it failed. */
    val failed: Boolean = false,
    /** Some source gave no answer, so it may still have this title. */
    val incomplete: Boolean = false,
) {
    /** The user has confirmed migrating it to [target]. */
    val isConfirmed: Boolean
        get() = state == State.QUEUED || state == State.MIGRATING

    @Serializable
    enum class State {
        SEARCHING,
        NOT_FOUND,
        MATCHED,
        QUEUED,
        MIGRATING,
    }
}

/**
 * [source] and [url] tell whether [mangaId] is still the same entry, as ids get reused once an entry is deleted.
 */
@Serializable
data class MigrationTarget(
    val mangaId: Long,
    val source: Long,
    val url: String,
    val chaptersFetchedAt: Long? = null,
)

/**
 * The options a search was started with, so changing them later doesn't affect titles already queued.
 */
@Serializable
data class MigrationSearch(
    val sourceIds: List<Long>,
    val extraQuery: String? = null,
    val deepSearch: Boolean = false,
    val prioritizeByChapters: Boolean = false,
    val hideUnmatched: Boolean = false,
    val hideWithoutUpdates: Boolean = false,
)
