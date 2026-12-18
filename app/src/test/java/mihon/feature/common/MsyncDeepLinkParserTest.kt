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
    fun `ignores unrelated hosts and purely numeric slugs without title`() {
        assertNull(MsyncDeepLinkParser.parse("https://example.com/manga/solo-leveling"))
        assertNull(MsyncDeepLinkParser.parse("https://msync.glcode.id/title/987654"))
        assertNull(MsyncDeepLinkParser.parse(""))
    }
}
