package mihon.feature.migration.list.search

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.Collections

class BaseSmartSearchEngineTest {

    private val queries = Collections.synchronizedList(mutableListOf<String>())
    private val engine = Engine()

    @Test
    fun `a deep search needs one request when the title is found right away`() = runTest {
        val found = engine.find("Dukedom's Legendary Prodigy") { query ->
            queries += query
            listOf("Legendary Moonlight Sculptor", "Dukedom's Legendary Prodigy (Novel)", "Dukedom's Legendary Prodigy")
        }

        assertEquals("Dukedom's Legendary Prodigy (Novel)", found)
        assertEquals(1, queries.size)
    }

    @Test
    fun `a deep search tries the other queries when the first finds nothing exact`() = runTest {
        val found = engine.find("Noble Lady Reformation Guide") { query ->
            queries += query
            if (query == "noble lady reformation guide") listOf("Noble Lady") else listOf("Noble Lady Reform Guide")
        }

        assertEquals("Noble Lady Reform Guide", found)
        assertEquals(5, queries.size)
    }

    @Test
    fun `a deep search finds nothing when no result comes close`() = runTest {
        assertNull(engine.find("Noble Lady Reformation Guide") { listOf("Zzz") })
    }

    private class Engine : BaseSmartSearchEngine<String>() {
        override fun getTitle(result: String) = result

        suspend fun find(title: String, searchAction: SearchAction<String>) = deepSearch(searchAction, title)
    }
}
