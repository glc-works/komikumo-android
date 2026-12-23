package mihon.feature.extension

import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.onEach
import logcat.LogPriority
import mihon.domain.extension.model.ContentWarning
import mihon.feature.library.MissingSourceGroup
import mihon.sync.model.SyncInstalledExtension
import tachiyomi.core.common.util.system.logcat

/**
 * @property inactive names of extensions that are on the device but provide no source, which installing can't fix.
 * @property outdated names of working extensions that need an update to provide a source the library uses.
 * @property unavailable names no readable repo offers.
 * @property hiddenCount extensions kept out by the content warnings the user chose. Only counted, never named.
 */
data class MissingExtensionsPlan(
    val toInstall: List<Extension.Available>,
    val inactive: List<String>,
    val outdated: List<String>,
    val unavailable: List<String>,
    val hiddenCount: Int,
)

/**
 * Decides which extensions to install so that every source the library uses, and every extension the other synced
 * devices have, ends up on this one.
 *
 * @param listings every store's raw listing, in store order.
 */
fun planMissingExtensions(
    missingSources: List<MissingSourceGroup>,
    peerExtensions: Collection<SyncInstalledExtension>,
    installed: Collection<Extension.Installed>,
    listings: List<Extension.Available>,
    enabledContentWarnings: Set<ContentWarning>,
): MissingExtensionsPlan {
    val installedByPkg = installed.associateBy { it.pkgName }
    val toInstall = LinkedHashMap<String, Extension.Available>()
    val inactive = sortedSetOf(String.CASE_INSENSITIVE_ORDER)
    val outdated = sortedSetOf(String.CASE_INSENSITIVE_ORDER)
    val unavailable = HashMap<Any, String>()
    val hiddenPkgs = HashSet<String>()

    fun reportNotLoaded(extension: Extension.NotLoaded) {
        if (extension.reason == Extension.NotLoaded.Reason.Filtered) {
            hiddenPkgs += extension.pkgName
        } else {
            inactive += extension.name
        }
    }

    fun choose(key: Any, name: String, candidates: List<Extension.Available>) {
        val allowed = candidates.filter { it.contentWarning in enabledContentWarnings }
        when {
            candidates.isEmpty() -> unavailable[key] = name
            allowed.isEmpty() -> hiddenPkgs += candidates.first().pkgName
            else -> {
                val preferred = allowed.first()
                val newest = allowed
                    .filter { it.pkgName == preferred.pkgName && it.store.signingKey == preferred.store.signingKey }
                    .maxWith(compareBy<Extension.Available> { it.versionCode }.thenBy { it.libVersion })
                toInstall.putIfAbsent(newest.pkgName, newest)
            }
        }
    }

    val listingsByPkg = listings.groupBy { it.pkgName }
    peerExtensions.groupBy { it.pkgName }.forEach { (pkgName, reports) ->
        val existing = installedByPkg[pkgName]
        if (existing != null) {
            if (existing is Extension.NotLoaded) reportNotLoaded(existing)
            return@forEach
        }
        val signatures = reports.flatMapTo(HashSet()) { it.signatures }
        choose(
            key = pkgName,
            name = reports.first().name,
            candidates = listingsByPkg[pkgName].orEmpty().filter { it.store.signingKey in signatures },
        )
    }

    missingSources.forEach { group ->
        val candidates = listings.filter { listing -> listing.sources.any { it.id == group.sourceId } }
        if (toInstall.values.any { chosen -> chosen.sources.any { it.id == group.sourceId } }) return@forEach
        val (onDevice, others) = candidates.partition { it.pkgName in installedByPkg }
        val existing = onDevice.map { installedByPkg.getValue(it.pkgName) }
        val notLoaded = existing.firstNotNullOfOrNull { it as? Extension.NotLoaded }
        val updatable = existing.firstOrNull { it is Extension.Loaded && it.findUpdate(onDevice) != null }
        when {
            updatable != null -> outdated += updatable.name
            notLoaded != null -> reportNotLoaded(notLoaded)
            else -> choose(group.sourceId, group.sourceName, others)
        }
    }

    return MissingExtensionsPlan(
        toInstall = toInstall.values.sortedWith(
            compareBy<Extension.Available, String>(String.CASE_INSENSITIVE_ORDER) { it.name },
        ),
        inactive = inactive.toList(),
        outdated = outdated.toList(),
        // A library source can be served by another repo's build of an extension a peer has
        unavailable = unavailable
            .filterKeys { it !in toInstall.keys }
            .values
            .toSortedSet(String.CASE_INSENSITIVE_ORDER)
            .toList(),
        hiddenCount = hiddenPkgs.size,
    )
}

/**
 * Installs one extension at a time, so Android never stacks its prompts, and moves on when one is declined or fails.
 */
suspend fun installSequentially(
    extensions: List<Extension.Available>,
    install: (Extension.Available) -> Flow<InstallStep>,
    cancelInstall: (Extension.Available) -> Unit,
    onStep: (Extension.Available, InstallStep) -> Unit,
) {
    for (extension in extensions) {
        try {
            install(extension)
                .onEach { onStep(extension, it) }
                .firstOrNull { it.isCompleted() }
                ?: onStep(extension, InstallStep.Error)
        } catch (e: CancellationException) {
            cancelInstall(extension)
            throw e
        } catch (e: Exception) {
            extension.logcat(LogPriority.ERROR, e) { "Failed to install ${extension.pkgName}" }
            onStep(extension, InstallStep.Error)
        }
    }
}
