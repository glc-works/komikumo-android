package eu.kanade.tachiyomi.source

import eu.kanade.tachiyomi.extension.ExtensionManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import mihon.feature.portable.PortablePluginManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.repository.StubSourceRepository

@OptIn(ExperimentalCoroutinesApi::class)
class AndroidSourceManagerTest {

    private val listed = mutableMapOf<Long, StubSource>()
    private val saved = SavedSources()

    @Test
    fun `a source that isn't installed gets its name once a store lists it`() = runTest {
        val manager = manager(backgroundScope)
        assertEquals("$MISSING", manager.getOrStub(MISSING).toString())

        listed[MISSING] = StubSource(id = MISSING, language = "en", name = "Asura Scans")

        assertEquals("Asura Scans (EN)", manager.getOrStub(MISSING).toString())
        runCurrent()
        assertEquals("Asura Scans", saved.getStubSource(MISSING)?.name)
    }

    @Test
    fun `keeps the name when the stores can't be read`() = runTest {
        saved.upsertStubSource(MISSING, language = "en", name = "Asura Scans")

        assertEquals("Asura Scans (EN)", manager(backgroundScope).getOrStub(MISSING).toString())
    }

    private fun manager(scope: CoroutineScope) = AndroidSourceManager(
        scope = scope,
        extensionManager = mockk<ExtensionManager> {
            every { loadedExtensionsFlow } returns flowOf(emptyList())
            every { getSourceData(any()) } answers { listed[firstArg()] }
        },
        portablePluginManager = mockk<PortablePluginManager> {
            every { sourcesFlow } returns flowOf(emptyList())
        },
        sourceRepository = saved,
        localSource = mockk(),
        msyncCatalogSource = mockk(),
        downloadManager = lazy { error("Not needed") },
    )

    private class SavedSources : StubSourceRepository {
        private val sources = MutableStateFlow(emptyMap<Long, StubSource>())

        override fun subscribeAll(): Flow<List<StubSource>> = sources.map { it.values.toList() }

        override suspend fun getStubSource(id: Long): StubSource? = sources.value[id]

        override suspend fun upsertStubSource(id: Long, language: String, name: String) {
            sources.update { it + (id to StubSource(id = id, language = language, name = name)) }
        }
    }

    companion object {
        private const val MISSING = 6247824327199706550L
    }
}
