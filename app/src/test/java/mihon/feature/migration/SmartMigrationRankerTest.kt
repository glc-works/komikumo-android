package mihon.feature.migration

import mihon.feature.social.CloudSourceAvailabilityRecord
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SmartMigrationRankerTest {

    @Test
    fun `parseMihonSourceId accepts only opaque numeric mihon keys`() {
        assertEquals(123456789L, SmartMigrationRanker.parseMihonSourceId("mihon:123456789"))
        assertNull(SmartMigrationRanker.parseMihonSourceId("msync:mangadex"))
        assertNull(SmartMigrationRanker.parseMihonSourceId("https://example.com"))
        assertNull(SmartMigrationRanker.parseMihonSourceId("mihon:0"))
        assertNull(SmartMigrationRanker.parseMihonSourceId("mihon:abc"))
    }

    @Test
    fun `rankSourceIds prioritizes installed confirmed sources by latest chapter then report count`() {
        val installed = listOf(100L, 200L, 300L, 400L, 500L)
        val availability = listOf(
            CloudSourceAvailabilityRecord(sourceKey = "mihon:999", latestChapter = 500.0, reportCount = 99),
            CloudSourceAvailabilityRecord(sourceKey = "msync:other", latestChapter = 400.0, reportCount = 50),
            CloudSourceAvailabilityRecord(sourceKey = "mihon:400", latestChapter = 120.0, reportCount = 3),
            CloudSourceAvailabilityRecord(sourceKey = "mihon:200", latestChapter = 125.0, reportCount = 1),
            CloudSourceAvailabilityRecord(sourceKey = "mihon:300", latestChapter = 120.0, reportCount = 9),
            // Current source 100 should not be boosted ahead of migration targets
            CloudSourceAvailabilityRecord(sourceKey = "mihon:100", latestChapter = 130.0, reportCount = 20),
        )

        val ranked = SmartMigrationRanker.rankSourceIds(
            installedSourceIds = installed,
            availability = availability,
            excludeSourceId = 100L,
        )

        assertEquals(listOf(200L, 300L, 400L, 100L, 500L), ranked)
    }

    @Test
    fun `rankSourceIds preserves original order when no installed sources match`() {
        val installed = listOf(10L, 20L, 30L)
        val availability = listOf(
            CloudSourceAvailabilityRecord(sourceKey = "mihon:999", latestChapter = 50.0, reportCount = 5),
        )

        assertEquals(installed, SmartMigrationRanker.rankSourceIds(installed, availability, excludeSourceId = 10L))
    }

    @Test
    fun `reportedSourceIds keeps the order of the installed sources`() {
        val availability = listOf(
            CloudSourceAvailabilityRecord(sourceKey = "mihon:30", latestChapter = 50.0),
            CloudSourceAvailabilityRecord(sourceKey = "mihon:20", latestChapter = 40.0),
            CloudSourceAvailabilityRecord(sourceKey = "mihon:10", latestChapter = 60.0),
            CloudSourceAvailabilityRecord(sourceKey = "mihon:999", latestChapter = 70.0),
        )

        assertEquals(
            listOf(20L, 30L),
            SmartMigrationRanker.reportedSourceIds(listOf(10L, 20L, 30L, 40L), availability, excludeSourceId = 10L),
        )
    }
}
