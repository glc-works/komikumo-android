package tachiyomi.data

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * Exposes batched SQLDelight transactions to dependent modules (such as `:sync`) without leaking
 * SQLDelight's `SuspendingTransacter` supertype onto their compile classpath.
 */
interface DatabaseTransactionRunner {
    suspend fun <T> runInTransaction(block: suspend () -> T): T

    companion object {
        val Passthrough: DatabaseTransactionRunner = object : DatabaseTransactionRunner {
            override suspend fun <T> runInTransaction(block: suspend () -> T): T = block()
        }
    }
}

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class SqlDelightDatabaseTransactionRunner(
    private val database: Database,
) : DatabaseTransactionRunner {
    override suspend fun <T> runInTransaction(block: suspend () -> T): T = database.transactionWithResult {
        block()
    }
}
