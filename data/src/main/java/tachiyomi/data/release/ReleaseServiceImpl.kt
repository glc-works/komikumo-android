package tachiyomi.data.release

import android.os.Build
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.parseAs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import tachiyomi.domain.release.interactor.GetApplicationRelease
import tachiyomi.domain.release.model.Release
import tachiyomi.domain.release.service.ReleaseService

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class ReleaseServiceImpl(
    private val networkService: NetworkHelper,
    private val json: Json,
) : ReleaseService {

    override suspend fun latest(arguments: GetApplicationRelease.Arguments): Release? {
        val releasesUrl = "https://api.github.com/repos/${arguments.repository}/releases"
        val release = withContext(Dispatchers.IO) {
            with(json) {
                if (arguments.isNightly) {
                    // Nightly and stable share one repo; /releases/latest skips the nightly pre-releases.
                    networkService.client
                        .newCall(GET(releasesUrl))
                        .awaitSuccess()
                        .parseAs<List<GithubRelease>>()
                        .firstOrNull { it.version.startsWith("r") }
                } else {
                    networkService.client
                        .newCall(GET("$releasesUrl/latest"))
                        .awaitSuccess()
                        .parseAs<GithubRelease>()
                }
            }
        } ?: return null

        val downloadLink = getDownloadLink(release = release, isFoss = arguments.isFoss) ?: return null

        return Release(
            version = release.version,
            info = release.info.orEmpty().substringBeforeLast("<!-->").replace(gitHubUsernameMentionRegex) { mention ->
                "[${mention.value}](https://github.com/${mention.value.substring(1)})"
            },
            releaseLink = release.releaseLink,
            downloadLink = downloadLink,
        )
    }

    private fun getDownloadLink(release: GithubRelease, isFoss: Boolean): String? =
        resolveDownloadLink(
            assets = release.assets,
            isFoss = isFoss,
            primaryAbi = Build.SUPPORTED_ABIS.firstOrNull(),
        )

    companion object {
        private const val FOSS = "foss"
        private val BUILD_TYPES = listOf(FOSS, "arm64-v8a", "armeabi-v7a", "x86_64", "x86")
        private val NON_STANDARD_VARIANT_MARKERS = listOf("-clean_", "-nogms_", "-clean-", "-nogms-")

        fun resolveDownloadLink(
            assets: List<GitHubAsset>,
            isFoss: Boolean,
            primaryAbi: String?,
        ): String? {
            val apkAssets = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
            val candidates = if (isFoss) {
                apkAssets
            } else {
                // Exclude alternative flavor APKs so they cannot overwrite the standard universal fallback in map[null].
                apkAssets.filterNot { asset ->
                    NON_STANDARD_VARIANT_MARKERS.any { marker ->
                        asset.name.contains(marker, ignoreCase = true)
                    }
                }
            }
            val map = candidates.associate { asset ->
                BUILD_TYPES.find { "-$it" in asset.name } to asset.downloadLink
            }

            return if (!isFoss) {
                primaryAbi?.let { map[it] } ?: map[null]
            } else {
                map[FOSS]
            }
        }

        /**
         * Regular expression that matches a mention to a valid GitHub username, like it's
         * done in GitHub Flavored Markdown. It follows these constraints:
         *
         * - Alphanumeric with single hyphens (no consecutive hyphens)
         * - Cannot begin or end with a hyphen
         * - Max length of 39 characters
         *
         * Reference: https://stackoverflow.com/a/30281147
         */
        private val gitHubUsernameMentionRegex = """\B@([a-z0-9](?:-(?=[a-z0-9])|[a-z0-9]){0,38}(?<=[a-z0-9]))"""
            .toRegex(RegexOption.IGNORE_CASE)
    }
}
