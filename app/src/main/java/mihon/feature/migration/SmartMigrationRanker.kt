package mihon.feature.migration

import mihon.feature.social.CloudSourceAvailabilityRecord

/**
 * Prioritizes already-installed migration sources using opaque server source availability signals
 * (`mihon:<sourceId>`). Never introduces uninstalled sources or external URLs.
 */
object SmartMigrationRanker {

    private val MIHON_KEY_REGEX = Regex("""^mihon:(\d{1,24})$""")

    fun parseMihonSourceId(sourceKey: String): Long? {
        val match = MIHON_KEY_REGEX.matchEntire(sourceKey.trim()) ?: return null
        return match.groupValues[1].toLongOrNull()?.takeIf { it > 0L }
    }

    fun rankSourceIds(
        installedSourceIds: List<Long>,
        availability: List<CloudSourceAvailabilityRecord>,
        excludeSourceId: Long? = null,
    ): List<Long> {
        if (installedSourceIds.size <= 1 || availability.isEmpty()) return installedSourceIds

        val indexBySource = HashMap<Long, Int>(installedSourceIds.size)
        for ((idx, id) in installedSourceIds.withIndex()) {
            indexBySource.putIfAbsent(id, idx)
        }

        val bestSignalBySource = HashMap<Long, CloudSourceAvailabilityRecord>()
        for (record in availability) {
            val sourceId = parseMihonSourceId(record.sourceKey) ?: continue
            if (sourceId !in indexBySource) continue
            if (excludeSourceId != null && sourceId == excludeSourceId) continue
            val existing = bestSignalBySource[sourceId]
            if (existing == null || isBetterSignal(record, existing)) {
                bestSignalBySource[sourceId] = record
            }
        }
        if (bestSignalBySource.isEmpty()) return installedSourceIds

        val prioritized = bestSignalBySource.entries
            .sortedWith(
                compareByDescending<Map.Entry<Long, CloudSourceAvailabilityRecord>> {
                    it.value.latestChapter ?: -1.0
                }
                    .thenByDescending { it.value.reportCount }
                    .thenBy { indexBySource[it.key] ?: Int.MAX_VALUE },
            )
            .map { it.key }

        val prioritizedSet = prioritized.toHashSet()
        val remaining = installedSourceIds.filter { it !in prioritizedSet }
        return prioritized + remaining
    }

    /**
     * Those of [installedSourceIds] that are known to have the title, in the order they are in there.
     */
    fun reportedSourceIds(
        installedSourceIds: List<Long>,
        availability: List<CloudSourceAvailabilityRecord>,
        excludeSourceId: Long? = null,
    ): List<Long> {
        val reported = availability.mapNotNull { parseMihonSourceId(it.sourceKey) }.toSet()
        return installedSourceIds.filter { it in reported && it != excludeSourceId }
    }

    private fun isBetterSignal(
        candidate: CloudSourceAvailabilityRecord,
        current: CloudSourceAvailabilityRecord,
    ): Boolean {
        val candCh = candidate.latestChapter ?: -1.0
        val currCh = current.latestChapter ?: -1.0
        if (candCh != currCh) return candCh > currCh
        return candidate.reportCount > current.reportCount
    }
}
