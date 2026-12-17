package mihon.feature.stats

import eu.kanade.presentation.more.stats.StatsScreenState
import java.util.Locale

/**
 * Formats a concise, privacy-safe plain-text Reading Wrapped summary card from [StatsScreenState.Success].
 * Never includes source URLs or vault titles.
 */
object ReadingWrappedFormatter {

    fun format(state: StatsScreenState.Success): String {
        val lines = mutableListOf<String>()
        val header = buildString {
            append("📚 Reading Wrapped · Mihon Sync")
            if (!state.activeProfileName.isNullOrBlank()) {
                append(" (")
                append(state.activeProfileName.trim())
                append(")")
            }
        }
        lines += header
        lines +=
            "• Library: ${state.overview.libraryMangaCount} titles (${state.overview.completedMangaCount} completed)"
        lines += "• Chapters read: ${state.chapters.readChapterCount}"

        val durationLabel = formatDuration(state.overview.totalReadDuration)
        if (durationLabel != null) {
            lines += "• Reading time: $durationLabel"
        }

        val activity = state.insights.activity
        if (activity.currentStreakDays > 0 || activity.longestStreakDays > 0) {
            lines += "• Streak: ${activity.currentStreakDays}d current · ${activity.longestStreakDays}d best"
        }
        if (activity.chaptersLast14Days > 0) {
            lines += "• Last 14 days: ${activity.chaptersLast14Days} chapters"
        }

        val meanScore = state.trackers.meanScore
        if (meanScore.isFinite() && meanScore > 0.0) {
            lines += String.format(Locale.US, "• Mean score: %.1f / 10", meanScore)
        }

        val topGenres = state.insights.topGenres.take(5).map { it.displayName }.filter { it.isNotBlank() }
        if (topGenres.isNotEmpty()) {
            lines += "• Top genres: ${topGenres.joinToString(", ")}"
        }

        lines += "msync.glcode.id"
        return lines.joinToString("\n")
    }

    internal fun formatDuration(durationMs: Long): String? {
        if (durationMs < 60_000L) return null
        val totalMinutes = durationMs / 60_000L
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return when {
            hours > 0L && minutes > 0L -> "${hours}h ${minutes}m"
            hours > 0L -> "${hours}h"
            else -> "${minutes}m"
        }
    }
}
