package mihon.feature.migration.background

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps a title from being migrated while the reader has it open, and the reader from loading it halfway through.
 */
@Inject
@SingleIn(AppScope::class)
class OpenReaderTracker {
    private val mutex = Mutex()
    private val readers = MutableStateFlow<Map<Any, Long>>(emptyMap())

    val openMangaIds: Flow<Set<Long>> = readers.map { it.values.toSet() }

    val currentOpenMangaIds: Set<Long>
        get() = readers.value.values.toSet()

    /**
     * Waits for the title being migrated right now, then registers [reader] until [onClosed].
     */
    suspend fun onOpened(reader: Any, mangaId: Long) = mutex.withLock {
        // A reader that was closed while waiting has already unregistered
        currentCoroutineContext().ensureActive()
        readers.value += reader to mangaId
    }

    suspend fun onClosed(reader: Any) = mutex.withLock {
        readers.value -= reader
    }

    /**
     * @return false without running [block] if any of [mangaIds] is open.
     */
    suspend fun runIfClosed(mangaIds: Set<Long>, block: suspend () -> Unit): Boolean = mutex.withLock {
        if (currentOpenMangaIds.any { it in mangaIds }) return@withLock false
        block()
        true
    }
}
