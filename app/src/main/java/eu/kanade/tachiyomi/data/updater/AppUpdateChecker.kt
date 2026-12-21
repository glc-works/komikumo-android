package eu.kanade.tachiyomi.data.updater

import android.os.Build
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.util.system.isFossBuildType
import eu.kanade.tachiyomi.util.system.isNightlyBuildType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import logcat.LogPriority
import okhttp3.Request
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.release.interactor.GetApplicationRelease
import tachiyomi.domain.release.model.Release
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

@Inject
class AppUpdateChecker(
    private val getApplicationRelease: GetApplicationRelease,
    private val network: NetworkHelper,
) {

    suspend fun checkForUpdate(forceCheck: Boolean = false): GetApplicationRelease.Result {
        val args = GetApplicationRelease.Arguments(
            isFossBuildType,
            isNightlyBuildType,
            BuildConfig.COMMIT_COUNT.toInt(),
            BuildConfig.VERSION_NAME,
            GITHUB_REPO,
            forceCheck,
        )
        val isCleanBuild = BuildConfig.BUILD_TYPE.equals("clean", ignoreCase = true)
        val isNoGmsStable = !args.isNightly && !args.isFoss && !isCleanBuild && !BuildConfig.TELEMETRY_INCLUDED
        val supportedAbis = Build.SUPPORTED_ABIS.toList()
        return withContext(Dispatchers.IO) {
            val result = checkWithFallback(
                primaryCheck = {
                    withTimeout(UPDATE_CHECK_TIMEOUT_MS) {
                        checkViaStaticFeed(
                            repository = args.repository,
                            isNightly = args.isNightly,
                            currentCommitCount = args.commitCount,
                            currentVersionName = args.versionName,
                            supportedAbis = supportedAbis,
                            noGms = isNoGmsStable,
                            clean = isCleanBuild,
                        )
                    }
                },
                fallbackCheck = {
                    checkWithFallback(
                        primaryCheck = {
                            withTimeoutOrNull(UPDATE_CHECK_TIMEOUT_MS) {
                                getApplicationRelease.await(args)
                            } ?: throw SocketTimeoutException("GitHub API update check timed out")
                        },
                        fallbackCheck = if (!args.isNightly && !args.isFoss) {
                            {
                                withTimeout(UPDATE_CHECK_TIMEOUT_MS) {
                                    checkLatestViaWebRedirect(
                                        repository = args.repository,
                                        currentVersionName = args.versionName,
                                        supportedAbis = supportedAbis,
                                        noGms = isNoGmsStable,
                                        clean = isCleanBuild,
                                    )
                                }
                            }
                        } else {
                            null
                        },
                    )
                },
            )
            if ((isNoGmsStable || isCleanBuild) && result is GetApplicationRelease.Result.NewUpdate) {
                val variantUrl = AppUpdateFallbackResolver.buildAssetDownloadUrl(
                    repository = args.repository,
                    tag = result.release.version,
                    supportedAbis = supportedAbis,
                    noGms = isNoGmsStable,
                    clean = isCleanBuild,
                )
                GetApplicationRelease.Result.NewUpdate(result.release.copy(downloadLink = variantUrl))
            } else {
                result
            }
        }
    }

    private suspend fun checkViaStaticFeed(
        repository: String,
        isNightly: Boolean,
        currentCommitCount: Int,
        currentVersionName: String,
        supportedAbis: List<String>,
        noGms: Boolean = false,
        clean: Boolean = false,
    ): GetApplicationRelease.Result {
        val feedFile = if (isNightly) "nightly.json" else "stable.json"
        val feedUrl = "https://github.com/$repository/releases/download/update-feed/$feedFile"
        val client = network.client.newBuilder()
            .cache(null)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(UPDATE_CHECK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()

        val request = Request.Builder()
            .url(feedUrl)
            .header("Accept", "application/json")
            .get()
            .build()

        val body = client.newCall(request).await().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("Static update feed returned HTTP ${response.code}")
            }
            response.body.string()
        }
        return AppUpdateStaticFeedParser.resolveFeedResult(
            feedJson = body,
            repository = repository,
            isNightly = isNightly,
            currentCommitCount = currentCommitCount,
            currentVersionName = currentVersionName,
            supportedAbis = supportedAbis,
            noGms = noGms,
            clean = clean,
        )
    }

    private suspend fun checkLatestViaWebRedirect(
        repository: String,
        currentVersionName: String,
        supportedAbis: List<String>,
        noGms: Boolean = false,
        clean: Boolean = false,
    ): GetApplicationRelease.Result {
        val latestUrl = "https://github.com/$repository/releases/latest"
        // Use a dedicated short-timeout client with redirects disabled so GitHub's 302 Location header
        // resolves the latest tag directly without consuming the 60 req/hr unauthenticated API quota.
        val client = network.client.newBuilder()
            .cache(null)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(UPDATE_CHECK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()

        val request = Request.Builder()
            .url(latestUrl)
            .head()
            .build()

        val location = client.newCall(request).await().use { response ->
            if (response.code !in 300..399) {
                throw IllegalStateException("Unexpected HTTP ${response.code} from GitHub Releases")
            }
            response.header("Location")
        }

        val tag = AppUpdateFallbackResolver.extractTagFromRedirectLocation(location)
            ?: throw IllegalStateException("Could not parse release tag from redirect")

        if (!AppUpdateFallbackResolver.isNewerStableVersion(tag, currentVersionName)) {
            return GetApplicationRelease.Result.NoNewUpdate
        }

        val downloadLink = AppUpdateFallbackResolver.buildAssetDownloadUrl(
            repository = repository,
            tag = tag,
            supportedAbis = supportedAbis,
            noGms = noGms,
            clean = clean,
        )
        return GetApplicationRelease.Result.NewUpdate(
            Release(
                version = tag,
                info = "",
                releaseLink = "https://github.com/$repository/releases/tag/$tag",
                downloadLink = downloadLink,
            ),
        )
    }

    companion object {
        internal const val UPDATE_CHECK_TIMEOUT_MS = 15_000L

        internal suspend fun checkWithFallback(
            primaryCheck: suspend () -> GetApplicationRelease.Result,
            fallbackCheck: (suspend () -> GetApplicationRelease.Result)?,
        ): GetApplicationRelease.Result {
            val primaryError = try {
                return primaryCheck()
            } catch (e: TimeoutCancellationException) {
                e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e
            }

            if (fallbackCheck == null) throw primaryError

            logcat(LogPriority.WARN, primaryError) {
                "Primary update check failed; trying fallback"
            }

            return try {
                fallbackCheck()
            } catch (e: TimeoutCancellationException) {
                throw primaryError
            } catch (e: CancellationException) {
                throw e
            } catch (fallbackError: Exception) {
                logcat(LogPriority.ERROR, fallbackError) { "Fallback update check also failed" }
                throw primaryError
            }
        }
    }
}

@Serializable
data class StaticUpdateFeedAsset(
    val name: String,
    @SerialName("browser_download_url") val browserDownloadUrl: String,
)

@Serializable
data class StaticUpdateFeedReleaseNote(
    @SerialName("tag_name") val tagName: String,
    @SerialName("published_at") val publishedAt: String = "",
    val body: String = "",
)

@Serializable
data class StaticUpdateFeedPayload(
    @SerialName("tag_name") val tagName: String,
    val body: String = "",
    @SerialName("html_url") val htmlUrl: String = "",
    val assets: List<StaticUpdateFeedAsset> = emptyList(),
    @SerialName("recent_releases") val recentReleases: List<StaticUpdateFeedReleaseNote> = emptyList(),
)

/**
 * Pure JVM parser for the static `update-feed` release metadata (`stable.json` / `nightly.json`)
 * published by `.github/workflows/sync-release.yml` and `sync-nightly.yml`.
 */
object AppUpdateStaticFeedParser {
    private val json = Json { ignoreUnknownKeys = true }
    private val WHATS_CHANGED_HEADER_REGEX = Regex("^#{1,3}\\s+what'?s\\s+changed\\s*$", RegexOption.IGNORE_CASE)
    private val FULL_CHANGELOG_LINE_REGEX = Regex("^\\*{0,2}full\\s+changelog\\*{0,2}\\s*:.*$", RegexOption.IGNORE_CASE)
    private val EXCESS_BLANK_LINES_REGEX = Regex("\\n{3,}")

    fun resolveFeedResult(
        feedJson: String,
        repository: String,
        isNightly: Boolean,
        currentCommitCount: Int,
        currentVersionName: String,
        supportedAbis: List<String>,
        noGms: Boolean = false,
        clean: Boolean = false,
    ): GetApplicationRelease.Result {
        val feed = json.decodeFromString(StaticUpdateFeedPayload.serializer(), feedJson)
        val tag = feed.tagName.trim()
        if (tag.isEmpty()) {
            throw IllegalStateException("Empty tag_name in static update feed")
        }
        val isNewer = if (isNightly) {
            val remoteCommit = tag.removePrefix("r").toIntOrNull()
                ?: throw IllegalStateException("Invalid nightly tag in static feed: $tag")
            remoteCommit > currentCommitCount
        } else {
            AppUpdateFallbackResolver.isNewerStableVersion(tag, currentVersionName)
        }
        if (!isNewer) {
            return GetApplicationRelease.Result.NoNewUpdate
        }

        val expectedSuffix = when {
            clean -> if ("arm64-v8a" in supportedAbis) "clean_arm64-v8a.apk" else "clean_universal.apk"
            noGms -> if ("arm64-v8a" in supportedAbis) "nogms_arm64-v8a.apk" else "nogms_universal.apk"
            else -> {
                val abi = supportedAbis.firstOrNull { it == "arm64-v8a" || it == "armeabi-v7a" } ?: "universal"
                "-$abi.apk"
            }
        }
        val downloadLink = feed.assets
            .firstOrNull { asset ->
                asset.name.endsWith(expectedSuffix) &&
                    (clean || !asset.name.contains("clean_")) &&
                    (noGms || !asset.name.contains("nogms_"))
            }
            ?.browserDownloadUrl
            ?.takeIf { it.startsWith("https://") }
            ?: AppUpdateFallbackResolver.buildAssetDownloadUrl(
                repository = repository,
                tag = tag,
                supportedAbis = supportedAbis,
                noGms = noGms,
                clean = clean,
            )

        val releaseLink = feed.htmlUrl.trim()
            .takeIf { it.startsWith("https://") }
            ?: "https://github.com/$repository/releases/tag/$tag"

        val changelogInfo = if (isNightly) {
            feed.body.trim()
        } else {
            buildCumulativeChangelog(
                latestTag = tag,
                latestBody = feed.body,
                recentReleases = feed.recentReleases,
                currentVersionName = currentVersionName,
                repository = repository,
            )
        }

        return GetApplicationRelease.Result.NewUpdate(
            Release(
                version = tag,
                info = changelogInfo,
                releaseLink = releaseLink,
                downloadLink = downloadLink,
            ),
        )
    }

    fun buildCumulativeChangelog(
        latestTag: String,
        latestBody: String,
        recentReleases: List<StaticUpdateFeedReleaseNote>,
        currentVersionName: String,
        repository: String,
    ): String {
        val normalizedLatestTag = latestTag.trim()
        val trimmedLatestBody = latestBody.trim()
        if (recentReleases.isEmpty()) {
            return trimmedLatestBody
        }

        val entriesByTag = LinkedHashMap<String, String>()
        entriesByTag[normalizedLatestTag] = trimmedLatestBody
        for (release in recentReleases) {
            val relTag = release.tagName.trim()
            if (relTag.isEmpty()) continue
            val existing = entriesByTag[relTag]
            if (existing == null || existing.isEmpty()) {
                entriesByTag[relTag] = release.body.trim()
            }
        }

        val newerEntries = entriesByTag.entries
            .filter { (relTag, _) ->
                val cmpCurrent = AppUpdateFallbackResolver.compareStableVersions(relTag, currentVersionName)
                val cmpLatest = AppUpdateFallbackResolver.compareStableVersions(relTag, normalizedLatestTag)
                cmpCurrent != null && cmpCurrent > 0 && cmpLatest != null && cmpLatest <= 0
            }
            .sortedWith { a, b ->
                AppUpdateFallbackResolver.compareStableVersions(b.key, a.key) ?: 0
            }

        if (newerEntries.size <= 1) {
            return trimmedLatestBody
        }

        val sections = newerEntries.mapNotNull { (relTag, rawBody) ->
            val cleaned = cleanReleaseBodyForCumulativeSection(rawBody)
            val content = cleaned.ifBlank { rawBody.trim() }
            if (content.isBlank()) {
                null
            } else {
                "## $relTag\n$content"
            }
        }
        if (sections.size <= 1) {
            return trimmedLatestBody
        }

        val baseTag = "v${currentVersionName.trim().removePrefix("v")}"
        val compareFooter = "**Full Changelog**: https://github.com/$repository/compare/$baseTag...$normalizedLatestTag"
        return (sections + compareFooter).joinToString(separator = "\n\n")
    }

    internal fun cleanReleaseBodyForCumulativeSection(rawBody: String): String {
        return rawBody
            .replace("\r\n", "\n")
            .lineSequence()
            .filterNot { line ->
                val trimmed = line.trim()
                WHATS_CHANGED_HEADER_REGEX.matches(trimmed) || FULL_CHANGELOG_LINE_REGEX.matches(trimmed)
            }
            .joinToString("\n")
            .replace(EXCESS_BLANK_LINES_REGEX, "\n\n")
            .trim()
    }
}

/**
 * Pure JVM helper for resolving the latest Stable MSync release from GitHub's non-API
 * `/releases/latest` 302 redirect when `api.github.com` is rate-limited or unreachable.
 */
object AppUpdateFallbackResolver {

    private val SYNC_REVISION_REGEX = "-sync\\.(\\d+)".toRegex()
    private val KNOWN_ABIS = setOf("arm64-v8a", "armeabi-v7a")

    fun extractTagFromRedirectLocation(location: String?): String? {
        val raw = location?.trim() ?: return null
        val marker = "/releases/tag/"
        val idx = raw.indexOf(marker)
        if (idx < 0) return null
        val tag = raw.substring(idx + marker.length)
            .substringBefore('?')
            .substringBefore('#')
            .trim()
            .trimEnd('/')
        return tag.takeIf { it.isNotEmpty() && '/' !in it }
    }

    fun compareStableVersions(a: String, b: String): Int? {
        val (aUpstream, aSync) = stableParts(a) ?: return null
        val (bUpstream, bSync) = stableParts(b) ?: return null
        val upstreamSize = maxOf(aUpstream.size, bUpstream.size)
        val aList = aUpstream + List(upstreamSize - aUpstream.size) { 0 } + aSync
        val bList = bUpstream + List(upstreamSize - bUpstream.size) { 0 } + bSync
        return aList.zip(bList)
            .firstOrNull { (x, y) -> x != y }
            ?.let { (x, y) -> x.compareTo(y) }
            ?: 0
    }

    fun isNewerStableVersion(remoteTag: String, currentVersionName: String): Boolean {
        return (compareStableVersions(remoteTag, currentVersionName) ?: return false) > 0
    }

    fun buildAssetDownloadUrl(
        repository: String,
        tag: String,
        supportedAbis: List<String>,
        noGms: Boolean = false,
        clean: Boolean = false,
    ): String {
        if (clean) {
            val preferred = if ("arm64-v8a" in supportedAbis) "clean_arm64-v8a" else "clean_universal"
            return "https://github.com/$repository/releases/download/$tag/mihon-sync-$tag-$preferred.apk"
        }
        if (noGms) {
            val preferred = if ("arm64-v8a" in supportedAbis) "nogms_arm64-v8a" else "nogms_universal"
            return "https://github.com/$repository/releases/download/$tag/mihon-sync-$tag-$preferred.apk"
        }
        val preferredAbi = supportedAbis.firstOrNull { it in KNOWN_ABIS } ?: "universal"
        return "https://github.com/$repository/releases/download/$tag/mihon-sync-$tag-$preferredAbi.apk"
    }

    private fun stableParts(version: String): Pair<List<Int>, Int>? {
        val upstreamTokens = version.substringBefore("-")
            .replace("[^\\d.]".toRegex(), "")
            .split(".")
            .filter { it.isNotEmpty() }
        if (upstreamTokens.isEmpty()) return null
        val upstream = upstreamTokens.mapNotNull { it.toIntOrNull() }
        if (upstream.size != upstreamTokens.size) return null
        val sync = SYNC_REVISION_REGEX.find(version)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return upstream to sync
    }
}

// FORK -->
val GITHUB_REPO: String by lazy {
    "glc-works/komikumo-android"
}

val RELEASE_TAG: String by lazy {
    if (isNightlyBuildType) {
        "r${BuildConfig.COMMIT_COUNT}"
    } else {
        "v${BuildConfig.VERSION_NAME}"
    }
}

val RELEASE_URL = "https://github.com/$GITHUB_REPO/releases"
// <-- FORK
