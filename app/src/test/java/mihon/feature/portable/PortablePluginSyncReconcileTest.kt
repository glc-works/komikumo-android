package mihon.feature.portable

import android.content.Context
import eu.kanade.tachiyomi.network.NetworkHelper
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import mihon.feature.profile.ProfileManager
import mihon.sync.engine.PortableRepoSyncBridgeHolder
import mihon.sync.engine.SyncEventRecorder
import mihon.sync.model.SyncPortableInstalledPlugin
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.KeyPairGenerator
import java.security.Signature

class PortablePluginSyncReconcileTest {

    private fun buildTestBundle(pluginId: String, isNsfw: Boolean): PluginBundle.DeclarativeHtml {
        return PluginBundle.DeclarativeHtml(
            manifest = SourcePluginManifest(
                pluginId = pluginId,
                name = "Plugin $pluginId",
                lang = "en",
                version = "1.0.0",
                isNsfw = isNsfw,
                allowedHosts = listOf("repo.example.org"),
            ),
            baseUrl = "https://repo.example.org",
            searchUrlTemplate = "https://repo.example.org/search?q={query}",
            search = HtmlSearchSelectors(item = ".item", title = ".t", url = "a"),
            chapters = HtmlChapterSelectors(item = ".ch", name = ".n", url = "a"),
            pages = HtmlPageSelectors(image = "img"),
        )
    }

    private fun createSignedRepo(
        indexUrl: String,
        bundles: Map<String, PluginBundle>,
    ): Pair<String, String> {
        val kpg = KeyPairGenerator.getInstance("Ed25519")
        val kp = kpg.generateKeyPair()
        val rawPub32 = kp.public.encoded.copyOfRange(kp.public.encoded.size - 32, kp.public.encoded.size)
        val pubHex = rawPub32.joinToString("") { "%02x".format(it) }

        val entries = bundles.map { (pluginUrl, bundle) ->
            val rawJson = PortablePluginSecurity.json.encodeToString(PluginBundle.serializer(), bundle)
            val sha = PortablePluginSecurity.sha256Hex(rawJson.toByteArray(Charsets.UTF_8))
            PluginRepoEntry(
                manifest = bundle.manifest,
                kind = SourcePluginKind.DECLARATIVE_HTML,
                pluginUrl = pluginUrl,
                sha256Hex = sha,
            )
        }
        val repoIndex = PluginRepoIndex(
            repoId = "community-repo",
            name = "Community Repo",
            website = "https://repo.example.org",
            signingKeyHex = pubHex,
            updatedAtMs = 10_000L,
            plugins = entries,
        )
        val payloadJson = PortablePluginSecurity.json.encodeToString(PluginRepoIndex.serializer(), repoIndex)
        val sig = Signature.getInstance("Ed25519").run {
            initSign(kp.private)
            update(payloadJson.toByteArray(Charsets.UTF_8))
            sign()
        }
        val signedJson = PortablePluginSecurity.json.encodeToString(
            SignedPluginRepoIndex.serializer(),
            SignedPluginRepoIndex(
                payloadJson = payloadJson,
                signatureHex = sig.joinToString("") { "%02x".format(it) },
            ),
        )
        return pubHex to signedJson
    }

    private fun fakeHttpClient(responses: Map<String, String>): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val body = responses[url]
                if (body == null) {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(404)
                        .message("Not Found")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                }
            }
            .build()
    }

    private class StatefulPreferenceStore : tachiyomi.core.common.preference.PreferenceStore {
        private val map = HashMap<String, kotlinx.coroutines.flow.MutableStateFlow<Any>>()

        @Suppress("UNCHECKED_CAST")
        private fun <T : Any> pref(key: String, defaultValue: T): tachiyomi.core.common.preference.Preference<T> {
            val flow = map.getOrPut(key) { kotlinx.coroutines.flow.MutableStateFlow(defaultValue) }
            return object : tachiyomi.core.common.preference.Preference<T> {
                override fun key(): String = key
                override fun get(): T = flow.value as T
                override fun set(value: T) {
                    flow.value = value
                }
                override fun isSet(): Boolean = map.containsKey(key)
                override fun delete() {
                    flow.value = defaultValue
                }
                override fun defaultValue(): T = defaultValue
                override fun changes(): kotlinx.coroutines.flow.Flow<T> = flow as kotlinx.coroutines.flow.Flow<T>
                override fun stateIn(scope: CoroutineScope): kotlinx.coroutines.flow.StateFlow<T> =
                    flow as kotlinx.coroutines.flow.StateFlow<T>
            }
        }

        override fun getString(key: String, defaultValue: String) = pref(key, defaultValue)
        override fun getLong(key: String, defaultValue: Long) = pref(key, defaultValue)
        override fun getInt(key: String, defaultValue: Int) = pref(key, defaultValue)
        override fun getFloat(key: String, defaultValue: Float) = pref(key, defaultValue)
        override fun getBoolean(key: String, defaultValue: Boolean) = pref(key, defaultValue)
        override fun getStringSet(key: String, defaultValue: Set<String>) = pref(key, defaultValue)
        override fun <T> getObjectFromString(
            key: String,
            defaultValue: T,
            serializer: (T) -> String,
            deserializer: (String) -> T,
        ) = throw UnsupportedOperationException()
        override fun <T> getObjectFromInt(
            key: String,
            defaultValue: T,
            serializer: (T) -> Int,
            deserializer: (Int) -> T,
        ) = throw UnsupportedOperationException()
        override fun <T> getObjectSetFromStringSet(
            key: String,
            defaultValue: Set<T>,
            serializer: (T) -> String,
            deserializer: (String) -> T?,
        ) = throw UnsupportedOperationException()
        override fun getAll(): Map<String, *> = map.mapValues { it.value.value }
    }

    private fun createManager(httpClient: OkHttpClient): Pair<PortablePluginManager, PortableRepoSyncBridgeHolder> {
        val prefStore = StatefulPreferenceStore()
        val json = Json { ignoreUnknownKeys = true }
        val profileManager = ProfileManager(prefStore, json)
        val context = mockk<Context>(relaxed = true)
        val networkHelper = mockk<NetworkHelper>(relaxed = true)
        every { networkHelper.client } returns httpClient
        val bridgeHolder = PortableRepoSyncBridgeHolder()
        val recorder = mockk<SyncEventRecorder>(relaxed = true)
        val manager = PortablePluginManager(
            scope = CoroutineScope(SupervisorJob()),
            context = context,
            preferenceStore = prefStore,
            profileManager = profileManager,
            networkHelper = networkHelper,
            portableRepoSyncBridgeHolder = bridgeHolder,
            syncEventRecorder = recorder,
        )
        return manager to bridgeHolder
    }

    @Test
    fun `reconcileRemoteInstalledPlugins verifies SHA-256, blocks NSFW on SFW profile, and honors LWW tombstones`() =
        runBlocking {
            val indexUrl = "https://repo.example.org/index.json"
            val sfwUrl = "https://repo.example.org/sfw.msync-src.json"
            val tamperedUrl = "https://repo.example.org/tampered.msync-src.json"
            val nsfwUrl = "https://repo.example.org/nsfw.msync-src.json"

            val sfwBundle = buildTestBundle("org.example.sfw", isNsfw = false)
            val tamperedBundle = buildTestBundle("org.example.tampered", isNsfw = false)
            val nsfwBundle = buildTestBundle("org.example.nsfw", isNsfw = true)

            val sfwJson = PortablePluginSecurity.json.encodeToString(PluginBundle.serializer(), sfwBundle)
            val nsfwJson = PortablePluginSecurity.json.encodeToString(PluginBundle.serializer(), nsfwBundle)
            val sfwSha = PortablePluginSecurity.sha256Hex(sfwJson.toByteArray(Charsets.UTF_8))

            val (pubHex, signedRepoJson) = createSignedRepo(
                indexUrl = indexUrl,
                bundles = mapOf(
                    sfwUrl to sfwBundle,
                    tamperedUrl to tamperedBundle,
                    nsfwUrl to nsfwBundle,
                ),
            )

            // Serve tampered JSON bytes for tamperedUrl to trigger SHA-256 mismatch
            val tamperedServedJson = sfwJson.replace("org.example.sfw", "org.example.tampered-evil")
            val client = fakeHttpClient(
                mapOf(
                    indexUrl to signedRepoJson,
                    sfwUrl to sfwJson,
                    tamperedUrl to tamperedServedJson,
                    nsfwUrl to nsfwJson,
                ),
            )
            val (manager, bridgeHolder) = createManager(client)

            assertTrue(
                manager.addAndVerifyRepo(indexUrl, expectedSigningKeyHex = pubHex, httpClient = client).isSuccess,
            )

            val applied = manager.reconcileRemoteInstalledPlugins(
                repoIndexUrl = indexUrl,
                httpClient = client,
                remotePlugins = listOf(
                    SyncPortableInstalledPlugin(
                        pluginId = "org.example.sfw",
                        name = "SFW",
                        repoIndexUrl = indexUrl,
                        pluginUrl = sfwUrl,
                        sha256Hex = sfwSha,
                        isNsfw = false,
                        installedAtMs = 20_000L,
                        updatedAtMs = 20_000L,
                        deleted = false,
                    ),
                    SyncPortableInstalledPlugin(
                        pluginId = "org.example.tampered",
                        name = "Tampered",
                        repoIndexUrl = indexUrl,
                        pluginUrl = tamperedUrl,
                        isNsfw = false,
                        installedAtMs = 20_000L,
                        updatedAtMs = 20_000L,
                        deleted = false,
                    ),
                    SyncPortableInstalledPlugin(
                        pluginId = "org.example.nsfw",
                        name = "NSFW",
                        repoIndexUrl = indexUrl,
                        pluginUrl = nsfwUrl,
                        isNsfw = true,
                        installedAtMs = 20_000L,
                        updatedAtMs = 20_000L,
                        deleted = false,
                    ),
                    SyncPortableInstalledPlugin(
                        pluginId = "org.example.unanchored",
                        name = "Unanchored",
                        repoIndexUrl = indexUrl,
                        pluginUrl = "https://evil.example/unanchored.json",
                        isNsfw = false,
                        installedAtMs = 20_000L,
                        updatedAtMs = 20_000L,
                        deleted = false,
                    ),
                ),
            )

            assertEquals(1, applied)
            val installedIds = manager.state.value.installedPlugins.map { it.manifest.pluginId }
            assertEquals(listOf("org.example.sfw"), installedIds)

            val bridgeRepos = bridgeHolder.get()!!.listReposForProfile("default")
            assertEquals(1, bridgeRepos.size)
            assertEquals(listOf("org.example.sfw"), bridgeRepos.first().installedPlugins.map { it.pluginId })
            assertFalse(bridgeRepos.first().installedPlugins.first().deleted)

            // Remote uninstall with newer timestamp removes the locally installed plugin
            val farFuture = System.currentTimeMillis() + 60_000L
            val removed = manager.reconcileRemoteInstalledPlugins(
                repoIndexUrl = indexUrl,
                httpClient = client,
                remotePlugins = listOf(
                    SyncPortableInstalledPlugin(
                        pluginId = "org.example.sfw",
                        deleted = true,
                        updatedAtMs = farFuture,
                    ),
                ),
            )
            assertEquals(1, removed)
            assertTrue(manager.state.value.installedPlugins.isEmpty())

            // Stale remote install older than tombstone MUST NOT resurrect the plugin
            val resurrected = manager.reconcileRemoteInstalledPlugins(
                repoIndexUrl = indexUrl,
                httpClient = client,
                remotePlugins = listOf(
                    SyncPortableInstalledPlugin(
                        pluginId = "org.example.sfw",
                        repoIndexUrl = indexUrl,
                        pluginUrl = sfwUrl,
                        sha256Hex = sfwSha,
                        installedAtMs = farFuture - 10_000L,
                        updatedAtMs = farFuture - 10_000L,
                        deleted = false,
                    ),
                ),
            )
            assertEquals(0, resurrected)
            assertTrue(manager.state.value.installedPlugins.isEmpty())
        }

    @Test
    fun `PortableRepoSyncBridge isolates explicit profileId from active default profile`() = runBlocking {
        val indexUrl = "https://repo.example.org/index.json"
        val sfwUrl = "https://repo.example.org/sfw.msync-src.json"
        val sfwBundle = buildTestBundle("org.example.vaultonly", isNsfw = false)
        val sfwJson = PortablePluginSecurity.json.encodeToString(PluginBundle.serializer(), sfwBundle)
        val (pubHex, signedRepoJson) = createSignedRepo(
            indexUrl = indexUrl,
            bundles = mapOf(sfwUrl to sfwBundle),
        )
        val client = fakeHttpClient(mapOf(indexUrl to signedRepoJson, sfwUrl to sfwJson))
        val (manager, bridgeHolder) = createManager(client)
        val bridge = bridgeHolder.get()!!

        // Upsert into a non-active profileId while "default" remains active.
        bridge.onRemoteRepoUpserted(
            profileId = "prof_vault_x",
            repo = mihon.sync.engine.SyncedPortableRepo(
                indexUrl = indexUrl,
                name = "Community Repo",
                signingKeyHex = pubHex,
            ),
        )

        assertTrue(bridge.listReposForProfile("default").isEmpty())
        assertTrue(manager.state.value.repos.isEmpty())
        assertEquals(listOf(indexUrl), bridge.listReposForProfile("prof_vault_x").map { it.indexUrl })
    }

    @Test
    fun `resolvedIconModel prioritizes local file, explicit https iconUrl, manifest iconUrl, then safe favicon`() {
        val tempIcon = java.io.File.createTempFile("aidoku-icon-", ".png").apply {
            writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
            deleteOnExit()
        }
        val baseBundle = buildTestBundle("org.example.icons", isNsfw = false)
        val installedBase = InstalledPortablePlugin(
            manifest = baseBundle.manifest.copy(iconUrl = "https://cdn.example.org/manifest-icon.png"),
            kind = SourcePluginKind.DECLARATIVE_HTML,
            sha256Hex = "aa".repeat(32),
            bundle = baseBundle,
            installedAtMs = 1_000L,
            iconUrl = "https://cdn.example.org/entry-icon.png",
            localIconPath = tempIcon.absolutePath,
        )

        // 1. Local cached .aix icon file takes priority
        assertEquals(tempIcon, installedBase.resolvedIconModel())

        // 2. Explicit entry iconUrl comes next
        assertEquals(
            "https://cdn.example.org/entry-icon.png",
            installedBase.copy(localIconPath = "").resolvedIconModel(),
        )

        // 3. Manifest iconUrl comes next, skipping insecure/SSRF iconUrl
        assertEquals(
            "https://cdn.example.org/manifest-icon.png",
            installedBase.copy(localIconPath = "", iconUrl = "http://127.0.0.1/evil.png").resolvedIconModel(),
        )

        // 4. Safe HTTPS favicon fallback when both iconUrls are absent or unsafe
        assertEquals(
            "https://repo.example.org/favicon.ico",
            installedBase.copy(
                localIconPath = "",
                iconUrl = "",
                manifest = baseBundle.manifest.copy(iconUrl = "https://169.254.169.254/latest/meta-data"),
            ).resolvedIconModel(),
        )
    }
}
