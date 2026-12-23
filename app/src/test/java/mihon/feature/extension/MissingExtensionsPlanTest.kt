package mihon.feature.extension

import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import mihon.domain.extension.model.ContentWarning
import mihon.domain.extension.model.ExtensionStore
import mihon.feature.library.MissingSourceGroup
import mihon.sync.model.SyncInstalledExtension
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MissingExtensionsPlanTest {

    private val storeA = store("a")
    private val storeB = store("b")

    @Test
    fun `covers both library sources and extensions only a peer has`() {
        val plan = plan(
            missingSources = listOf(missingSource(1)),
            peerExtensions = listOf(synced("ext.peer", storeA)),
            listings = listOf(
                available("ext.library", storeA, sourceIds = listOf(1)),
                available("ext.peer", storeA, sourceIds = listOf(2)),
                available("ext.unrelated", storeA, sourceIds = listOf(3)),
            ),
        )

        plan.toInstall.map { it.pkgName } shouldContainExactly listOf("ext.library", "ext.peer")
        plan.unavailable.shouldBeEmpty()
    }

    @Test
    fun `installs an extension once when it is needed several times`() {
        val plan = plan(
            missingSources = listOf(missingSource(1), missingSource(2)),
            peerExtensions = listOf(synced("ext.multi", storeA), synced("ext.multi", storeA)),
            listings = listOf(available("ext.multi", storeA, sourceIds = listOf(1, 2))),
        )

        plan.toInstall.map { it.pkgName } shouldContainExactly listOf("ext.multi")
    }

    @Test
    fun `matches a peer extension only against stores with its signing key`() {
        val plan = plan(
            peerExtensions = listOf(synced("ext.one", storeB), synced("ext.two", storeB)),
            listings = listOf(
                available("ext.one", storeA, versionCode = 9),
                available("ext.one", storeB, versionCode = 3),
                available("ext.two", storeA),
            ),
        )

        plan.toInstall.map { it.pkgName to it.store } shouldContainExactly listOf("ext.one" to storeB)
        plan.unavailable shouldContainExactly listOf("ext.two")
    }

    @Test
    fun `takes the newest listing from the first store that offers a library source`() {
        val mirrorOfA = storeA.copy(indexUrl = "https://mirror.example")
        val plan = plan(
            missingSources = listOf(missingSource(1)),
            listings = listOf(
                available("ext.one", storeA, versionCode = 1, sourceIds = listOf(1)),
                available("ext.one", storeB, versionCode = 9, sourceIds = listOf(1)),
                available("ext.one", mirrorOfA, versionCode = 2, sourceIds = listOf(1)),
            ),
        )

        plan.toInstall.map { it.store to it.versionCode } shouldContainExactly listOf(mirrorOfA to 2L)
    }

    @Test
    fun `reports an installed extension that is not active instead of reinstalling it`() {
        val plan = plan(
            missingSources = listOf(missingSource(1)),
            peerExtensions = listOf(synced("ext.untrusted", storeA), synced("ext.loaded", storeA)),
            installed = listOf(
                loaded("ext.loaded"),
                notLoaded("ext.untrusted", Extension.NotLoaded.Reason.Untrusted("hash")),
                notLoaded("ext.failed", Extension.NotLoaded.Reason.Failed("", "")),
            ),
            listings = listOf(
                available("ext.loaded", storeA),
                available("ext.untrusted", storeA),
                available("ext.failed", storeA, sourceIds = listOf(1)),
            ),
        )

        plan.toInstall.shouldBeEmpty()
        plan.inactive shouldContainExactly listOf("ext.failed", "ext.untrusted")
    }

    @Test
    fun `reports a working extension whose installed version lacks the source as outdated`() {
        val plan = plan(
            missingSources = listOf(missingSource(1)),
            installed = listOf(loaded("ext.one")),
            listings = listOf(available("ext.one", storeA, versionCode = 2, sourceIds = listOf(1))),
        )

        plan.toInstall.shouldBeEmpty()
        plan.inactive.shouldBeEmpty()
        plan.outdated shouldContainExactly listOf("ext.one")
    }

    @Test
    fun `does not wait for an update signed with a key other than the installed extension's`() {
        val foreignUpdate = available("ext.one", storeB, versionCode = 2, sourceIds = listOf(1))
        val alternative = available("ext.other", storeB, sourceIds = listOf(1))
        fun planWith(vararg listings: Extension.Available) = plan(
            missingSources = listOf(missingSource(1)),
            installed = listOf(loaded("ext.one")),
            listings = listings.toList(),
        )

        val withAlternative = planWith(foreignUpdate, alternative)
        withAlternative.toInstall shouldContainExactly listOf(alternative)
        withAlternative.outdated.shouldBeEmpty()

        val withoutAlternative = planWith(foreignUpdate)
        withoutAlternative.outdated.shouldBeEmpty()
        withoutAlternative.unavailable shouldContainExactly listOf("Source 1")
    }

    @Test
    fun `does not call an extension unavailable when another store's build of it gets installed`() {
        val plan = plan(
            missingSources = listOf(missingSource(1)),
            peerExtensions = listOf(synced("ext.one", storeB)),
            listings = listOf(available("ext.one", storeA, sourceIds = listOf(1))),
        )

        plan.toInstall.map { it.store } shouldContainExactly listOf(storeA)
        plan.unavailable.shouldBeEmpty()
    }

    @Test
    fun `only counts what the content warning setting keeps out`() {
        val plan = plan(
            missingSources = listOf(missingSource(1)),
            peerExtensions = listOf(synced("ext.nsfw", storeA), synced("ext.filtered", storeA)),
            installed = listOf(notLoaded("ext.filtered", Extension.NotLoaded.Reason.Filtered)),
            listings = listOf(
                available("ext.nsfw", storeA, sourceIds = listOf(1), contentWarning = ContentWarning.NSFW),
                available("ext.filtered", storeA, contentWarning = ContentWarning.NSFW),
            ),
            enabledContentWarnings = setOf(ContentWarning.SAFE),
        )

        plan shouldBe MissingExtensionsPlan(
            toInstall = emptyList(),
            inactive = emptyList(),
            outdated = emptyList(),
            unavailable = emptyList(),
            hiddenCount = 2,
        )
    }

    @Test
    fun `reports sources no store offers`() {
        val plan = plan(missingSources = listOf(missingSource(1)))

        plan.toInstall.shouldBeEmpty()
        plan.unavailable shouldContainExactly listOf("Source 1")
    }

    @Test
    fun `queue waits for each install and continues past a decline or a failure`() = runTest {
        val steps = listOf("ext.declined", "ext.failed", "ext.crashed", "ext.empty", "ext.ok")
            .associateWith { MutableStateFlow<InstallStep>(InstallStep.Pending) }
        val started = mutableListOf<String>()
        val results = mutableMapOf<String, InstallStep>()
        val job = launch {
            installSequentially(
                extensions = steps.keys.map { available(it, storeA) },
                install = { extension ->
                    started += extension.pkgName
                    when (extension.pkgName) {
                        "ext.crashed" -> flow { error("crashed") }
                        "ext.empty" -> emptyFlow()
                        else -> steps.getValue(extension.pkgName)
                    }
                },
                cancelInstall = {},
                onStep = { extension, step -> results[extension.pkgName] = step },
            )
        }

        runCurrent()
        started shouldContainExactly listOf("ext.declined")
        steps.getValue("ext.declined").value = InstallStep.Idle
        runCurrent()
        started shouldContainExactly listOf("ext.declined", "ext.failed")
        steps.getValue("ext.failed").value = InstallStep.Error
        runCurrent()
        steps.getValue("ext.ok").value = InstallStep.Installed
        runCurrent()

        job.isCompleted shouldBe true
        results shouldBe mapOf(
            "ext.declined" to InstallStep.Idle,
            "ext.failed" to InstallStep.Error,
            "ext.crashed" to InstallStep.Error,
            "ext.empty" to InstallStep.Error,
            "ext.ok" to InstallStep.Installed,
        )
    }

    @Test
    fun `stopping the queue cancels the running install and starts no other`() = runTest {
        val started = mutableListOf<String>()
        val cancelled = mutableListOf<String>()
        val job = launch {
            installSequentially(
                extensions = listOf(available("ext.one", storeA), available("ext.two", storeA)),
                install = {
                    started += it.pkgName
                    MutableStateFlow(InstallStep.Installing)
                },
                cancelInstall = { cancelled += it.pkgName },
                onStep = { _, _ -> },
            )
        }
        runCurrent()
        job.cancel()
        runCurrent()

        started shouldContainExactly listOf("ext.one")
        cancelled shouldContainExactly listOf("ext.one")
    }

    private fun plan(
        missingSources: List<MissingSourceGroup> = emptyList(),
        peerExtensions: List<SyncInstalledExtension> = emptyList(),
        installed: List<Extension.Installed> = emptyList(),
        listings: List<Extension.Available> = emptyList(),
        enabledContentWarnings: Set<ContentWarning> = ContentWarning.entries.toSet(),
    ) = planMissingExtensions(missingSources, peerExtensions, installed, listings, enabledContentWarnings)

    private fun missingSource(id: Long) = MissingSourceGroup(
        sourceId = id,
        sourceName = "Source $id",
        mangaIds = listOf(id),
        sampleTitles = emptyList(),
    )

    private fun synced(pkgName: String, store: ExtensionStore) = SyncInstalledExtension(
        pkgName = pkgName,
        name = pkgName,
        signatures = listOf(store.signingKey),
    )

    private fun store(name: String) = ExtensionStore(
        indexUrl = "https://$name.example",
        name = name,
        badgeLabel = name,
        signingKey = "key-$name",
        contact = ExtensionStore.Contact(website = "https://$name.example", discord = null),
        isLegacy = false,
        extensionListUrl = null,
        iconUrl = null,
    )

    private fun available(
        pkgName: String,
        store: ExtensionStore,
        versionCode: Long = 1,
        sourceIds: List<Long> = emptyList(),
        contentWarning: ContentWarning = ContentWarning.SAFE,
    ) = Extension.Available(
        name = pkgName,
        pkgName = pkgName,
        versionName = "1.$versionCode",
        versionCode = versionCode,
        libVersion = 1.5,
        lang = "en",
        contentWarning = contentWarning,
        sources = sourceIds.map { Extension.Available.Source(id = it, lang = "en", name = "Source $it", baseUrl = "") },
        apkUrl = "",
        iconUrl = "",
        store = store,
    )

    private fun loaded(pkgName: String) = Extension.Loaded(
        name = pkgName,
        pkgName = pkgName,
        versionName = "1.1",
        versionCode = 1,
        libVersion = 1.5,
        lang = "en",
        contentWarning = ContentWarning.SAFE,
        isShared = true,
        signatures = listOf(storeA.signingKey),
        pkgFactory = null,
        sources = emptyList(),
    )

    private fun notLoaded(
        pkgName: String,
        reason: Extension.NotLoaded.Reason,
    ) = Extension.NotLoaded(
        name = pkgName,
        pkgName = pkgName,
        versionName = "1.1",
        versionCode = 1,
        isShared = true,
        contentWarning = ContentWarning.SAFE,
        signatures = listOf(storeA.signingKey),
        reason = reason,
    )
}
