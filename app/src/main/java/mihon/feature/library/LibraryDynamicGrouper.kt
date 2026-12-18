package mihon.feature.library

import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.ui.library.LibraryItem
import mihon.feature.search.TagNormalizer
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.track.model.Track

enum class LibraryGroupMode(val prefValue: Int) {
    DEFAULT(0),
    BY_SOURCE(1),
    BY_STATUS(2),
    BY_TRACKING(3),
    BY_UNREAD(4),
    BY_TAG(5),
    ;

    companion object {
        fun fromPrefValue(value: Int): LibraryGroupMode =
            entries.firstOrNull { it.prefValue == value } ?: DEFAULT
    }
}

object NsfwClassifier {

    private val NSFW_TAGS = setOf(
        "hentai",
        "adult",
        "smut",
        "erotica",
        "pornographic",
        "nsfw",
        "18+",
        "mature",
        "doujinshi",
        "ecchi",
        "borderline h",
        "explicit",
    )

    fun isNsfw(sourceIsNsfw: Boolean, genres: List<String>?): Boolean {
        if (sourceIsNsfw) return true
        if (genres.isNullOrEmpty()) return false
        return genres.any { raw ->
            val clean = raw.trim().lowercase()
            val canonicalId = TagNormalizer.canonicalize(clean)?.id
            clean in NSFW_TAGS || (canonicalId != null && canonicalId in NSFW_TAGS)
        }
    }
}

data class DynamicGroupLabels(
    val tracked: String = "Tracked",
    val untracked: String = "Untracked",
    val unread: String = "Unread",
    val caughtUp: String = "Caught up",
    val untagged: String = "Untagged",
    val statusOngoing: String = "Ongoing",
    val statusCompleted: String = "Completed",
    val statusLicensed: String = "Licensed",
    val statusPublishingFinished: String = "Publishing finished",
    val statusCancelled: String = "Cancelled",
    val statusOnHiatus: String = "On hiatus",
    val statusUnknown: String = "Unknown",
)

/**
 * Dynamically groups library entries into synthetic Category buckets without altering core database tables.
 */
object LibraryDynamicGrouper {

    fun group(
        items: List<LibraryItem>,
        mode: LibraryGroupMode,
        categories: List<Category>,
        showSystemCategory: Boolean,
        tracksMap: Map<Long, List<Track>>,
        defaultSortFlags: Long,
        labels: DynamicGroupLabels = DynamicGroupLabels(),
    ): Map<Category, List<Long>> {
        if (mode == LibraryGroupMode.DEFAULT) {
            val groupCache = mutableMapOf<Long, MutableList<Long>>()
            items.forEach { item ->
                item.libraryManga.categories.forEach { categoryId ->
                    groupCache.getOrPut(categoryId) { mutableListOf() }.add(item.id)
                }
            }
            return categories
                .filter { showSystemCategory || !it.isSystemCategory }
                .associateWith { groupCache[it.id]?.toList().orEmpty() }
        }

        val buckets = LinkedHashMap<String, MutableList<Long>>()

        when (mode) {
            LibraryGroupMode.BY_SOURCE -> {
                items.sortedBy { it.sourceName }.forEach { item ->
                    val label = item.sourceName.replaceFirstChar { it.uppercase() }.ifBlank { "Local" }
                    buckets.getOrPut(label) { mutableListOf() }.add(item.id)
                }
            }
            LibraryGroupMode.BY_STATUS -> {
                val order = listOf(
                    SManga.ONGOING to labels.statusOngoing,
                    SManga.COMPLETED to labels.statusCompleted,
                    SManga.PUBLISHING_FINISHED to labels.statusPublishingFinished,
                    SManga.ON_HIATUS to labels.statusOnHiatus,
                    SManga.CANCELLED to labels.statusCancelled,
                    SManga.LICENSED to labels.statusLicensed,
                    SManga.UNKNOWN to labels.statusUnknown,
                )
                val byStatus = items.groupBy { it.libraryManga.manga.status.code }
                for ((statusCode, label) in order) {
                    val matched = byStatus[statusCode].orEmpty()
                    if (matched.isNotEmpty()) {
                        buckets[label] = matched.mapTo(mutableListOf()) { it.id }
                    }
                }
            }
            LibraryGroupMode.BY_TRACKING -> {
                val tracked = mutableListOf<Long>()
                val untracked = mutableListOf<Long>()
                items.forEach { item ->
                    if (tracksMap[item.id].orEmpty().isNotEmpty()) {
                        tracked.add(item.id)
                    } else {
                        untracked.add(item.id)
                    }
                }
                if (tracked.isNotEmpty()) buckets[labels.tracked] = tracked
                if (untracked.isNotEmpty()) buckets[labels.untracked] = untracked
            }
            LibraryGroupMode.BY_UNREAD -> {
                val unread = mutableListOf<Long>()
                val caughtUp = mutableListOf<Long>()
                items.forEach { item ->
                    if (item.unreadCount > 0) unread.add(item.id) else caughtUp.add(item.id)
                }
                if (unread.isNotEmpty()) buckets[labels.unread] = unread
                if (caughtUp.isNotEmpty()) buckets[labels.caughtUp] = caughtUp
            }
            LibraryGroupMode.BY_TAG -> {
                val tagCounts = HashMap<String, MutableList<Long>>()
                val untagged = mutableListOf<Long>()
                items.forEach { item ->
                    val normalizedTags = item.libraryManga.manga.genre.orEmpty()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .map { g -> TagNormalizer.canonicalize(g)?.displayName ?: g }
                        .distinct()
                    if (normalizedTags.isEmpty()) {
                        untagged.add(item.id)
                    } else {
                        normalizedTags.forEach { normalized ->
                            tagCounts.getOrPut(normalized) { mutableListOf() }.add(item.id)
                        }
                    }
                }
                // Keep top 20 tags by frequency so tabs remain fast and navigable
                tagCounts.entries
                    .sortedWith(
                        compareByDescending<Map.Entry<String, MutableList<Long>>> {
                            it.value.size
                        }.thenBy { it.key },
                    )
                    .take(20)
                    .forEach { (tag, ids) -> buckets[tag] = ids }
                if (untagged.isNotEmpty()) buckets[labels.untagged] = untagged
            }
            LibraryGroupMode.DEFAULT -> Unit
        }

        if (buckets.isEmpty()) {
            return mapOf(
                Category(
                    id = SYNTHETIC_CATEGORY_ID_BASE,
                    name = labels.untagged,
                    order = 0L,
                    flags = defaultSortFlags,
                ) to emptyList(),
            )
        }

        val result = LinkedHashMap<Category, List<Long>>(buckets.size)
        var idx = 0L
        for ((name, ids) in buckets) {
            result[
                Category(
                    id = SYNTHETIC_CATEGORY_ID_BASE - idx,
                    name = name,
                    order = idx,
                    flags = defaultSortFlags,
                ),
            ] = ids
            idx++
        }
        return result
    }

    const val SYNTHETIC_CATEGORY_ID_BASE = -1000L

    fun isSyntheticCategory(category: Category?): Boolean =
        category != null && category.id <= SYNTHETIC_CATEGORY_ID_BASE
}
