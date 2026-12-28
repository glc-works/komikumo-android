package mihon.feature.migration.background

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import mihon.domain.migration.models.MigrationFlag
import mihon.feature.migration.background.MigrationEntry.State

/**
 * The titles being migrated. Every change is written to disk before it returns, and a title is in here only once.
 */
@Inject
@SingleIn(AppScope::class)
class MigrationQueue(
    private val store: MigrationSessionStore,
) {
    private val mutex = Mutex()
    private val state = MutableStateFlow<MigrationSession?>(null)

    val session: Flow<MigrationSession> = state.filterNotNull().onStart { current() }

    suspend fun current(): MigrationSession = state.value ?: update { it }

    /**
     * Starts searching for [mangaIds], again for those already in here unless they are confirmed.
     */
    suspend fun add(mangaIds: List<Long>, profileId: String, search: MigrationSearch) {
        update { session ->
            val searchId = (session.searches.keys.maxOrNull() ?: 0) + 1
            val confirmed = session.entries.filter { it.isConfirmed }.map { it.mangaId }.toSet()
            val added = mangaIds.distinct()
                .filter { it > 0 && it !in confirmed }
                .map { MigrationEntry(mangaId = it, profileId = profileId, searchId = searchId) }
            val addedIds = added.map { it.mangaId }.toSet()
            session.copy(
                entries = session.entries.filterNot { it.mangaId in addedIds } + added,
                searches = session.searches + (searchId to search),
            )
        }
    }

    /**
     * Uses [targetId], picked by the user, as the match for [mangaId].
     */
    suspend fun pick(mangaId: Long, targetId: Long) {
        if (targetId <= 0 || targetId == mangaId) return
        updateEntry(mangaId) {
            if (it.isConfirmed) {
                it
            } else {
                it.copy(state = State.SEARCHING, target = null, pickedMangaId = targetId, failed = false)
            }
        }
    }

    /**
     * Searches again for [mangaIds] that some source gave no answer for.
     */
    suspend fun retry(mangaIds: Collection<Long>) {
        val ids = mangaIds.toSet()
        update { session ->
            session.mapEntries {
                if (it.mangaId in ids && it.state == State.NOT_FOUND && it.incomplete) {
                    it.copy(state = State.SEARCHING, incomplete = false)
                } else {
                    it
                }
            }
        }
    }

    /**
     * Drops [mangaIds] that aren't confirmed.
     */
    suspend fun remove(mangaIds: Collection<Long>) {
        val ids = mangaIds.toSet()
        update { session -> session.filterEntries { it.isConfirmed || it.mangaId !in ids } }
    }

    /**
     * Migrates those of [mangaIds] that have a match, with the [flags] as they are now.
     */
    suspend fun confirm(mangaIds: Collection<Long>, replace: Boolean, flags: Set<MigrationFlag>) {
        val ids = mangaIds.toSet()
        update { session ->
            session.mapEntries {
                if (it.mangaId in ids && it.state == State.MATCHED && it.target != null) {
                    it.copy(
                        state = State.QUEUED,
                        replace = replace,
                        flags = MigrationFlag.toBit(flags),
                        failed = false,
                    )
                } else {
                    it
                }
            }
        }
    }

    /**
     * Takes back the confirmation of [mangaId] if it isn't being migrated yet.
     */
    suspend fun unconfirm(mangaId: Long) = updateEntry(mangaId, ::unconfirmed)

    /**
     * Stops all work but keeps the matches already found, unconfirmed.
     */
    suspend fun cancel() {
        update { session ->
            session.filterEntries { it.state != State.SEARCHING }
                .mapEntries(::unconfirmed)
                .copy(movedCount = 0, failedCount = 0)
        }
    }

    /**
     * Drops [mangaIds], except the one being migrated as that can't stop halfway.
     */
    suspend fun discard(mangaIds: Collection<Long>) {
        val ids = mangaIds.toSet()
        update { session -> session.filterEntries { it.state == State.MIGRATING || it.mangaId !in ids } }
    }

    /**
     * Stores the outcome of searching for [entry], unless it was changed in the meantime.
     *
     * @param target null if no source has it.
     * @param hide drops the title instead.
     */
    suspend fun finishSearch(entry: MigrationEntry, target: MigrationTarget?, incomplete: Boolean, hide: Boolean) {
        update { session ->
            when {
                session[entry.mangaId] != entry -> session
                hide -> session.filterEntries { it.mangaId != entry.mangaId }
                else -> session.mapEntries {
                    if (it.mangaId != entry.mangaId) return@mapEntries it
                    it.copy(
                        state = if (target != null) State.MATCHED else State.NOT_FOUND,
                        target = target,
                        pickedMangaId = null,
                        incomplete = incomplete,
                    )
                }
            }
        }
    }

    /**
     * Marks [entry] as being migrated, which it stays until [finishMigration] even if the app is closed.
     *
     * @return false if it was changed in the meantime.
     */
    suspend fun startMigration(entry: MigrationEntry): Boolean {
        val started = entry.copy(state = State.MIGRATING)
        return updateEntry(entry.mangaId) { if (it == entry) started else it }[entry.mangaId] == started
    }

    /**
     * Makes sure that nothing but the downloads is left to do for [mangaId] if the app is closed now.
     */
    suspend fun markMoved(mangaId: Long) = updateEntry(mangaId) { it.copy(moved = true) }

    suspend fun finishMigration(mangaId: Long, outcome: MigrationOutcome) {
        update { session ->
            // Taken back or dropped by the user before it was started
            if (session[mangaId]?.isConfirmed != true) return@update session
            when (outcome) {
                MigrationOutcome.MOVED -> session.filterEntries { it.mangaId != mangaId }
                    .copy(movedCount = session.movedCount + 1)
                MigrationOutcome.DROPPED -> session.filterEntries { it.mangaId != mangaId }
                MigrationOutcome.FAILED, MigrationOutcome.TARGET_GONE -> session.mapEntries {
                    when {
                        it.mangaId != mangaId -> it
                        outcome == MigrationOutcome.FAILED -> it.copy(state = State.MATCHED, failed = true)
                        else -> it.copy(state = State.NOT_FOUND, target = null, failed = true)
                    }
                }.copy(failedCount = session.failedCount + 1)
            }
        }
    }

    suspend fun resetCounts() {
        update { it.copy(movedCount = 0, failedCount = 0) }
    }

    private fun unconfirmed(entry: MigrationEntry): MigrationEntry {
        return if (entry.state == State.QUEUED) entry.copy(state = State.MATCHED) else entry
    }

    private suspend fun updateEntry(mangaId: Long, transform: (MigrationEntry) -> MigrationEntry): MigrationSession {
        return update { session -> session.mapEntries { if (it.mangaId == mangaId) transform(it) else it } }
    }

    private suspend fun update(transform: (MigrationSession) -> MigrationSession): MigrationSession {
        // A caller that is cancelled meanwhile must not leave memory and disk apart
        return withContext(NonCancellable) {
            mutex.withLock {
                val old = state.value ?: store.load()
                val new = transform(old).withoutUnusedSearches()
                if (new != old) store.save(new)
                state.value = new
                new
            }
        }
    }

    private fun MigrationSession.withoutUnusedSearches(): MigrationSession {
        val used = entries.map { it.searchId }.toSet()
        return if (searches.keys == used) this else copy(searches = searches.filterKeys { it in used })
    }

    private fun MigrationSession.mapEntries(transform: (MigrationEntry) -> MigrationEntry): MigrationSession {
        return copy(entries = entries.map(transform))
    }

    private fun MigrationSession.filterEntries(predicate: (MigrationEntry) -> Boolean): MigrationSession {
        return copy(entries = entries.filter(predicate))
    }
}

enum class MigrationOutcome {
    MOVED,
    FAILED,

    /** The match was deleted, so another one is needed. */
    TARGET_GONE,

    /** The title has left the library, nothing to migrate. */
    DROPPED,
}
