package mihon.feature.migration.background

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import tachiyomi.core.common.Constants
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import mihon.i18n.fork.R as ForkR
import mihon.icons.materialsymbols.R as MaterialSymbolsR

/**
 * Shows counts only, as the titles may belong to a hidden profile.
 */
@Inject
class MigrationNotifier(
    private val context: Context,
) {

    fun showProgress(session: MigrationSession) {
        context.notify(Notifications.ID_MIGRATION_PROGRESS, progressNotification(session))
    }

    fun progressNotification(session: MigrationSession): Notification {
        val searched = session.entries.size - session.searchingCount
        val migrated = session.movedCount + session.failedCount
        val isMigrating = session.pendingCount > 0
        val done = if (isMigrating) migrated else searched
        val total = if (isMigrating) migrated + session.pendingCount else session.entries.size
        val lines = listOfNotNull(
            context.getString(ForkR.string.migration_background_processed, done, total).takeIf { isMigrating },
            context.getString(ForkR.string.migration_background_searched, searched, session.entries.size)
                .takeIf { session.searchingCount > 0 },
        )

        return context.notificationBuilder(Notifications.CHANNEL_LIBRARY_PROGRESS) {
            setSmallIcon(MaterialSymbolsR.drawable.rounded_refresh)
            setContentTitle(context.getString(ForkR.string.migration_background_title))
            setContentText(lines.joinToString(" · "))
            setProgress(total, done, total == 0)
            setOngoing(true)
            setOnlyAlertOnce(true)
            setContentIntent(openMigrationIntent())
            addAction(
                MaterialSymbolsR.drawable.rounded_close,
                context.stringResource(MR.strings.action_cancel),
                NotificationReceiver.cancelMigrationPendingBroadcast(context),
            )
        }.build()
    }

    fun showFinished(session: MigrationSession) {
        val lines = listOf(
            ForkR.string.migration_background_result_moved to session.movedCount,
            ForkR.string.migration_background_result_failed to session.failedCount,
            ForkR.string.migration_background_result_matched to session.matchedCount,
            ForkR.string.migration_background_result_incomplete to session.incompleteCount,
            // All others are done, so these are open in the reader
            ForkR.string.migration_background_result_waiting to session.pendingCount,
        )
            .filter { (_, count) -> count > 0 }
            .map { (text, count) -> context.getString(text, count) }
        if (lines.isEmpty()) return

        context.notify(Notifications.ID_MIGRATION_COMPLETE, Notifications.CHANNEL_LIBRARY_PROGRESS) {
            setSmallIcon(R.drawable.ic_mihon)
            setContentTitle(context.getString(ForkR.string.migration_background_finished))
            setContentText(lines.first())
            setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            setContentIntent(openMigrationIntent())
            setAutoCancel(true)
        }
    }

    private fun openMigrationIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            action = Constants.SHORTCUT_MIGRATION
        }
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
