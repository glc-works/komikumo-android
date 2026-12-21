package mihon.feature.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class MsyncDeepLinkParserTest {

    @Test
    fun `parses msync and web hub add-repo links`() {
        assertEquals(
            MsyncDeepLinkAction.AddRepo("https://example.com/index.min.json"),
            MsyncDeepLinkParser.parse("msync://add-repo?url=https%3A%2F%2Fexample.com%2Findex.min.json"),
        )
        assertEquals(
            MsyncDeepLinkAction.AddRepo("https://example.com/index.json"),
            MsyncDeepLinkParser.parse("https://msync.glcode.id/add-repo?url=https%3A%2F%2Fexample.com%2Findex.json"),
        )
        assertEquals(
            MsyncDeepLinkAction.OpenExtensionStores,
            MsyncDeepLinkParser.parse("https://msync.glcode.id/add-repo"),
        )
    }

    @Test
    fun `parses catalog title links preferring explicit title param and humanizing slug`() {
        assertEquals(
            MsyncDeepLinkAction.SearchTitle("Solo Leveling"),
            MsyncDeepLinkParser.parse("https://msync.glcode.id/title/solo-leveling-a1b2c3d4"),
        )
        assertEquals(
            MsyncDeepLinkAction.SearchTitle("Omniscient Reader"),
            MsyncDeepLinkParser.parse("https://msync.glcode.id/manga/12345?title=Omniscient+Reader"),
        )
        assertEquals(
            MsyncDeepLinkAction.SearchTitle("Frieren"),
            MsyncDeepLinkParser.parse("msync://search?q=Frieren"),
        )
        assertEquals(
            MsyncDeepLinkAction.OpenSyncSettings,
            MsyncDeepLinkParser.parse("msync://sync"),
        )
    }

    @Test
    fun `ignores unrelated hosts and opaque or numeric slugs without title`() {
        assertNull(MsyncDeepLinkParser.parse("https://example.com/manga/solo-leveling"))
        assertNull(MsyncDeepLinkParser.parse("https://msync.glcode.id/title/987654"))
        assertNull(MsyncDeepLinkParser.parse("https://msync.glcode.id/work/wrk_0123456789abcdef0123456789abcdef"))
        assertNull(MsyncDeepLinkParser.parse("https://msync.glcode.id/work/550e8400-e29b-41d4-a716-446655440000"))
        assertEquals(
            MsyncDeepLinkAction.SearchTitle("Solo Leveling"),
            MsyncDeepLinkParser.parse(
                "https://msync.glcode.id/work/wrk_0123456789abcdef0123456789abcdef?title=Solo+Leveling",
            ),
        )
        assertNull(MsyncDeepLinkParser.parse(""))
    }

    @Test
    fun `parses shared list deep links for web hub, komikumo, and msync schemes`() {
        assertEquals(
            MsyncDeepLinkAction.ImportList("sports-terbaik-a1b2c3"),
            MsyncDeepLinkParser.parse("https://msync.glcode.id/l/sports-terbaik-a1b2c3"),
        )
        assertEquals(
            MsyncDeepLinkAction.ImportList("manhwa-top-99"),
            MsyncDeepLinkParser.parse("https://msync.glcode.id/lists/manhwa-top-99"),
        )
        assertEquals(
            MsyncDeepLinkAction.ImportList("peak-fiction-42"),
            MsyncDeepLinkParser.parse("https://msync.glcode.id/reader?importList=peak-fiction-42"),
        )
        assertEquals(
            MsyncDeepLinkAction.ImportList("night-picks-77"),
            MsyncDeepLinkParser.parse("msync://list/night-picks-77"),
        )
        assertEquals(
            MsyncDeepLinkAction.ImportList("night-picks-88"),
            MsyncDeepLinkParser.parse("komikumo://list/night-picks-88"),
        )
        assertEquals(
            MsyncDeepLinkAction.AddRepo("https://example.com/komikumo.json"),
            MsyncDeepLinkParser.parse("komikumo://add-repo?url=https%3A%2F%2Fexample.com%2Fkomikumo.json"),
        )
        assertEquals(
            MsyncDeepLinkAction.SearchTitle("Frieren"),
            MsyncDeepLinkParser.parse("komikumo://search?q=Frieren"),
        )
        assertEquals(
            MsyncDeepLinkAction.OpenSyncSettings,
            MsyncDeepLinkParser.parse("komikumo://sync"),
        )
        assertEquals(
            MsyncDeepLinkAction.ImportList("sports-terbaik-a1b2c3"),
            MsyncDeepLinkParser.parse("https://komikumo.com/l/sports-terbaik-a1b2c3"),
        )
        assertEquals(
            MsyncDeepLinkAction.SearchTitle("Solo Leveling"),
            MsyncDeepLinkParser.parse("https://komikumo.com/title/solo-leveling-a1b2c3d4"),
        )
        assertEquals(
            MsyncDeepLinkAction.AddRepo("https://example.com/index.json"),
            MsyncDeepLinkParser.parse("https://komikumo.com/add-repo?url=https%3A%2F%2Fexample.com%2Findex.json"),
        )
    }
}
