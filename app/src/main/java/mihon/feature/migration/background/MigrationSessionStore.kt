package mihon.feature.migration.background

import android.content.Context
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.io.File

@Inject
class MigrationSessionStore(
    private val context: Context,
    private val json: Json,
) {
    // Manga ids are only valid on this device
    private val file: File
        get() = File(context.noBackupFilesDir, "migration_session.json")

    suspend fun load(): MigrationSession = withContext(Dispatchers.IO) {
        try {
            if (file.exists()) json.decodeFromString(file.readText()) else MigrationSession()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to read the migration session" }
            MigrationSession()
        }
    }

    suspend fun save(session: MigrationSession) = withContext(Dispatchers.IO) {
        try {
            val temp = File(file.path + ".tmp")
            temp.writeText(json.encodeToString(session))
            if (!temp.renameTo(file)) error("Couldn't replace ${file.name}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to save the migration session" }
        }
    }
}
