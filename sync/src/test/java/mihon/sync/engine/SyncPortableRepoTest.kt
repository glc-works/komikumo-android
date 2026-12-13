package mihon.sync.engine

import mihon.sync.model.SyncOpType
import mihon.sync.model.SyncOperation
import mihon.sync.model.SyncPortableInstalledPlugin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SyncPortableRepoTest {

    @Test
    fun `DeltaCodec compacts portable repo upsert and delete ops cleanly`() {
        val url = "https://aidoku.example/index.min.json"
        val syncedPlugin = SyncPortableInstalledPlugin(
            pluginId = "org.example.demo",
            name = "Demo Source",
            repoIndexUrl = url,
            pluginUrl = "https://aidoku.example/demo.msync-src.json",
            sha256Hex = "aa".repeat(32),
            isNsfw = false,
            installedAtMs = 2900L,
            updatedAtMs = 2900L,
            deleted = false,
        )
        val ops = listOf(
            SyncOperation(
                opId = "1",
                deviceId = "devA",
                seq = 1L,
                timestamp = 1000L,
                type = SyncOpType.PORTABLE_REPO_UPSERT,
                portableRepoUrl = url,
                portableRepoName = "Aidoku Community",
            ),
            SyncOperation(
                opId = "2",
                deviceId = "devA",
                seq = 2L,
                timestamp = 2000L,
                type = SyncOpType.PORTABLE_REPO_DELETE,
                portableRepoUrl = url,
            ),
            SyncOperation(
                opId = "3",
                deviceId = "devA",
                seq = 3L,
                timestamp = 3000L,
                type = SyncOpType.PORTABLE_REPO_UPSERT,
                portableRepoUrl = url,
                portableRepoName = "Aidoku Community v2",
                portableRepoSigningKey = "abcd",
                portableInstalledPlugins = listOf(syncedPlugin),
            ),
        )

        val compacted = DeltaCodec.compactOperations(ops)
        assertEquals(1, compacted.size)
        assertEquals(SyncOpType.PORTABLE_REPO_UPSERT, compacted.first().type)
        assertEquals("Aidoku Community v2", compacted.first().portableRepoName)
        assertEquals("abcd", compacted.first().portableRepoSigningKey)
        assertEquals(listOf(syncedPlugin), compacted.first().portableInstalledPlugins)
    }

    @Test
    fun `DeltaCodec decodes Web PWA portableInstalledPlugins installs and minimal tombstones`() {
        val webJsonl = """
            {"opId":"op_prepo_1","deviceId":"web-1","seq":1,"timestamp":5000,"type":"PORTABLE_REPO_UPSERT","portableRepoUrl":"https://repo.example.org/index.json","portableRepoName":"Community Repo","portableRepoSigningKey":"bb","portableInstalledPlugins":[{"pluginId":"org.example.reader","name":"Example Reader","repoIndexUrl":"https://repo.example.org/index.json","pluginUrl":"https://repo.example.org/reader.msync-src.json","sha256Hex":"cc","isNsfw":false,"installedAtMs":4900,"updatedAtMs":4900,"deleted":false},{"pluginId":"org.example.removed","deleted":true,"updatedAtMs":5100}]}
        """.trimIndent()
        val gzOut = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(gzOut).use { it.write(webJsonl.toByteArray(Charsets.UTF_8)) }

        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val decoded = DeltaCodec.decodeGzipJsonl(gzOut.toByteArray(), json)
        assertEquals(1, decoded.size)
        val plugins = decoded.first().portableInstalledPlugins.orEmpty()
        assertEquals(2, plugins.size)
        assertEquals("org.example.reader", plugins[0].pluginId)
        assertEquals("cc", plugins[0].sha256Hex)
        assertFalse(plugins[0].deleted)
        assertEquals("org.example.removed", plugins[1].pluginId)
        assertTrue(plugins[1].deleted)
        assertEquals(5100L, plugins[1].updatedAtMs)
    }
}
