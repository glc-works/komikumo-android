package eu.kanade.tachiyomi.data.updater

import eu.kanade.domain.ui.UiPreferences
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Test
import tachiyomi.domain.release.interactor.GetApplicationRelease
import tachiyomi.domain.release.model.Release
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

class AppUpdateCheckerTest {

    @Test
    fun `extractTagFromRedirectLocation parses standard GitHub release tag URLs`() {
        AppUpdateFallbackResolver.extractTagFromRedirectLocation(
            "https://github.com/glc-works/mihon-sync/releases/tag/v0.21.3-sync.9",
        ) shouldBe "v0.21.3-sync.9"

        AppUpdateFallbackResolver.extractTagFromRedirectLocation(
            "/glc-works/mihon-sync/releases/tag/v0.21.3-sync.10/?foo=bar#top",
        ) shouldBe "v0.21.3-sync.10"

        AppUpdateFallbackResolver.extractTagFromRedirectLocation(
            "https://github.com/glc-works/mihon-sync/releases",
        ) shouldBe null

        AppUpdateFallbackResolver.extractTagFromRedirectLocation(null) shouldBe null
    }

    @Test
    fun `isNewerStableVersion compares upstream and sync revisions accurately`() {
        AppUpdateFallbackResolver.isNewerStableVersion("v0.21.3-sync.9", "0.21.3-sync.4") shouldBe true
        AppUpdateFallbackResolver.isNewerStableVersion("v0.21.3-sync.10", "0.21.3-sync.9") shouldBe true
        AppUpdateFallbackResolver.isNewerStableVersion("v0.21.3-sync.9", "0.21.3-sync.9") shouldBe false
        AppUpdateFallbackResolver.isNewerStableVersion("v0.21.3-sync.8", "0.21.3-sync.9") shouldBe false
        AppUpdateFallbackResolver.isNewerStableVersion("v0.22.0-sync.1", "0.21.3-sync.99") shouldBe true
        AppUpdateFallbackResolver.isNewerStableVersion("invalid", "0.21.3-sync.9") shouldBe false
    }

    @Test
    fun `buildAssetDownloadUrl selects matching ABI or universal fallback`() {
        AppUpdateFallbackResolver.buildAssetDownloadUrl(
            repository = "glc-works/mihon-sync",
            tag = "v0.21.3-sync.10",
            supportedAbis = listOf("arm64-v8a", "armeabi-v7a"),
        ) shouldBe
            "https://github.com/glc-works/mihon-sync/releases/download/v0.21.3-sync.10/mihon-sync-v0.21.3-sync.10-arm64-v8a.apk"

        AppUpdateFallbackResolver.buildAssetDownloadUrl(
            repository = "glc-works/mihon-sync",
            tag = "v0.21.3-sync.10",
            supportedAbis = listOf("x86_64"),
        ) shouldBe
            "https://github.com/glc-works/mihon-sync/releases/download/v0.21.3-sync.10/mihon-sync-v0.21.3-sync.10-universal.apk"

        AppUpdateFallbackResolver.buildAssetDownloadUrl(
            repository = "glc-works/mihon-sync",
            tag = "v0.21.3-sync.11",
            supportedAbis = listOf("arm64-v8a", "armeabi-v7a"),
            noGms = true,
        ) shouldBe
            "https://github.com/glc-works/mihon-sync/releases/download/" +
            "v0.21.3-sync.11/mihon-sync-v0.21.3-sync.11-nogms_arm64-v8a.apk"

        AppUpdateFallbackResolver.buildAssetDownloadUrl(
            repository = "glc-works/mihon-sync",
            tag = "v0.21.3-sync.11",
            supportedAbis = listOf("armeabi-v7a"),
            noGms = true,
        ) shouldBe
            "https://github.com/glc-works/mihon-sync/releases/download/" +
            "v0.21.3-sync.11/mihon-sync-v0.21.3-sync.11-nogms_universal.apk"
    }

    @Test
    fun `checkWithFallback falls back cleanly on primary HTTP error or timeout`() = runTest {
        val fallbackRelease = Release(
            version = "v0.21.3-sync.10",
            info = "",
            releaseLink = "https://github.com/glc-works/mihon-sync/releases/tag/v0.21.3-sync.10",
            downloadLink = "https://github.com/glc-works/mihon-sync/releases/download/" +
                "v0.21.3-sync.10/mihon-sync-v0.21.3-sync.10-arm64-v8a.apk",
        )

        val rateLimitResult = AppUpdateChecker.checkWithFallback(
            primaryCheck = { throw IOException("HTTP error 403") },
            fallbackCheck = { GetApplicationRelease.Result.NewUpdate(fallbackRelease) },
        )
        rateLimitResult shouldBe GetApplicationRelease.Result.NewUpdate(fallbackRelease)

        val timeoutResult = AppUpdateChecker.checkWithFallback(
            primaryCheck = {
                withTimeout(10L) {
                    delay(1_000L)
                    GetApplicationRelease.Result.NoNewUpdate
                }
            },
            fallbackCheck = { GetApplicationRelease.Result.NoNewUpdate },
        )
        timeoutResult shouldBe GetApplicationRelease.Result.NoNewUpdate
    }

    @Test
    fun `checkWithFallback propagates CancellationException without calling fallback`() = runTest {
        var fallbackCalled = false
        shouldThrow<CancellationException> {
            AppUpdateChecker.checkWithFallback(
                primaryCheck = { throw CancellationException("cancelled by caller") },
                fallbackCheck = {
                    fallbackCalled = true
                    GetApplicationRelease.Result.NoNewUpdate
                },
            )
        }
        fallbackCalled shouldBe false
    }

    @Test
    fun `checkWithFallback throws ordinary SocketTimeoutException when both primary and fallback time out`() = runTest {
        shouldThrow<SocketTimeoutException> {
            AppUpdateChecker.checkWithFallback(
                primaryCheck = {
                    withTimeoutOrNull(10L) {
                        delay(1_000L)
                        GetApplicationRelease.Result.NoNewUpdate
                    } ?: throw SocketTimeoutException("GitHub API update check timed out")
                },
                fallbackCheck = {
                    withTimeout(10L) {
                        delay(1_000L)
                        GetApplicationRelease.Result.NoNewUpdate
                    }
                },
            )
        }
    }

    @Test
    fun `sanitizeTimeFormatter replaces corrupted CLDR marker patterns`() {
        val broken = DateTimeFormatter.ofPattern("HH '├minute:' mm'┤'", Locale.US)
        val fixed24 = UiPreferences.sanitizeTimeFormatter(broken, use24Hours = true, locale = Locale.US)
        fixed24.format(LocalTime.of(15, 41)) shouldBe "15:41"

        val fixed12 = UiPreferences.sanitizeTimeFormatter(broken, use24Hours = false, locale = Locale.US)
        fixed12.format(LocalTime.of(15, 41)) shouldBe "3:41 PM"

        val healthy = DateTimeFormatter.ofPattern("HH.mm", Locale.forLanguageTag("id-ID"))
        UiPreferences.sanitizeTimeFormatter(healthy, use24Hours = true, locale = Locale.forLanguageTag("id-ID"))
            .format(LocalTime.of(15, 41)) shouldBe "15.41"
    }

    @Test
    fun `AppUpdateStaticFeedParser resolves stable, noGms, clean, and nightly static feeds with changelog`() {
        val stableFeed = """
            {
              "channel": "stable",
              "tag_name": "v0.21.3-sync.30",
              "body": "### What's New\n- Static update feed\n- Community reviews",
              "html_url": "https://github.com/glc-works/mihon-sync/releases/tag/v0.21.3-sync.30",
              "assets": [
                {
                  "name": "mihon-sync-v0.21.3-sync.30-arm64-v8a.apk",
                  "browser_download_url": "https://github.com/glc-works/mihon-sync/releases/download/v0.21.3-sync.30/mihon-sync-v0.21.3-sync.30-arm64-v8a.apk"
                },
                {
                  "name": "mihon-sync-v0.21.3-sync.30-nogms_arm64-v8a.apk",
                  "browser_download_url": "https://github.com/glc-works/mihon-sync/releases/download/v0.21.3-sync.30/mihon-sync-v0.21.3-sync.30-nogms_arm64-v8a.apk"
                },
                {
                  "name": "mihon-sync-v0.21.3-sync.30-clean_arm64-v8a.apk",
                  "browser_download_url": "https://github.com/glc-works/mihon-sync/releases/download/v0.21.3-sync.30/mihon-sync-v0.21.3-sync.30-clean_arm64-v8a.apk"
                }
              ]
            }
        """.trimIndent()

        val stableUpdate = AppUpdateStaticFeedParser.resolveFeedResult(
            feedJson = stableFeed,
            repository = "glc-works/mihon-sync",
            isNightly = false,
            currentCommitCount = 100,
            currentVersionName = "0.21.3-sync.29",
            supportedAbis = listOf("arm64-v8a"),
        ) as GetApplicationRelease.Result.NewUpdate
        stableUpdate.release.version shouldBe "v0.21.3-sync.30"
        stableUpdate.release.info shouldBe "### What's New\n- Static update feed\n- Community reviews"
        stableUpdate.release.downloadLink shouldBe
            "https://github.com/glc-works/mihon-sync/releases/download/" +
            "v0.21.3-sync.30/mihon-sync-v0.21.3-sync.30-arm64-v8a.apk"

        val cleanUpdate = AppUpdateStaticFeedParser.resolveFeedResult(
            feedJson = stableFeed,
            repository = "glc-works/mihon-sync",
            isNightly = false,
            currentCommitCount = 100,
            currentVersionName = "0.21.3-sync.29",
            supportedAbis = listOf("arm64-v8a"),
            clean = true,
        ) as GetApplicationRelease.Result.NewUpdate
        cleanUpdate.release.downloadLink shouldBe
            "https://github.com/glc-works/mihon-sync/releases/download/" +
            "v0.21.3-sync.30/mihon-sync-v0.21.3-sync.30-clean_arm64-v8a.apk"

        val upToDate = AppUpdateStaticFeedParser.resolveFeedResult(
            feedJson = stableFeed,
            repository = "glc-works/mihon-sync",
            isNightly = false,
            currentCommitCount = 100,
            currentVersionName = "0.21.3-sync.30",
            supportedAbis = listOf("arm64-v8a"),
        )
        upToDate shouldBe GetApplicationRelease.Result.NoNewUpdate

        val nightlyFeed = """
            {
              "channel": "nightly",
              "tag_name": "r1234",
              "body": "Nightly r1234",
              "html_url": "https://github.com/glc-works/mihon-sync/releases/tag/r1234",
              "assets": [
                {
                  "name": "mihon-sync-r1234-arm64-v8a.apk",
                  "browser_download_url": "https://github.com/glc-works/mihon-sync/releases/download/r1234/mihon-sync-r1234-arm64-v8a.apk"
                }
              ]
            }
        """.trimIndent()
        val nightlyUpdate = AppUpdateStaticFeedParser.resolveFeedResult(
            feedJson = nightlyFeed,
            repository = "glc-works/mihon-sync",
            isNightly = true,
            currentCommitCount = 1230,
            currentVersionName = "0.21.3-sync.30",
            supportedAbis = listOf("arm64-v8a"),
        ) as GetApplicationRelease.Result.NewUpdate
        nightlyUpdate.release.version shouldBe "r1234"
    }

    @Test
    fun `AppUpdateStaticFeedParser builds cumulative changelog across multi-version jumps`() {
        val multiReleaseFeed = """
            {
              "channel": "stable",
              "tag_name": "v0.21.3-sync.40",
              "body": "## What's Changed\n* Unified Sources & Multi-Source Search by @dev in https://github.com/glc-works/mihon-sync/pull/67\n\n\n**Full Changelog**: https://github.com/glc-works/mihon-sync/compare/v0.21.3-sync.39...v0.21.3-sync.40",
              "html_url": "https://github.com/glc-works/mihon-sync/releases/tag/v0.21.3-sync.40",
              "assets": [
                {
                  "name": "mihon-sync-v0.21.3-sync.40-arm64-v8a.apk",
                  "browser_download_url": "https://github.com/glc-works/mihon-sync/releases/download/v0.21.3-sync.40/mihon-sync-v0.21.3-sync.40-arm64-v8a.apk"
                }
              ],
              "recent_releases": [
                {
                  "tag_name": "v0.21.3-sync.38",
                  "body": "## What's Changed\n* Fix Reader Settings bottom sheet\n\n**Full Changelog**: https://github.com/glc-works/mihon-sync/compare/v0.21.3-sync.37...v0.21.3-sync.38"
                },
                {
                  "tag_name": "v0.21.3-sync.40",
                  "body": "## What's Changed\n* Unified Sources & Multi-Source Search by @dev in https://github.com/glc-works/mihon-sync/pull/67\n\n**Full Changelog**: https://github.com/glc-works/mihon-sync/compare/v0.21.3-sync.39...v0.21.3-sync.40"
                },
                {
                  "tag_name": "v0.21.3-sync.39",
                  "body": "## What's Changed\n* Add Library Duplicate Detector\n\n**Full Changelog**: https://github.com/glc-works/mihon-sync/compare/v0.21.3-sync.38...v0.21.3-sync.39"
                },
                {
                  "tag_name": "v0.21.3-sync.37",
                  "body": "## What's Changed\n* Batch source migration overhaul\n\n**Full Changelog**: https://github.com/glc-works/mihon-sync/compare/v0.21.3-sync.36...v0.21.3-sync.37"
                },
                {
                  "tag_name": "v0.21.3-sync.36",
                  "body": "## What's Changed\n* Port upstream Mihon improvements"
                },
                {
                  "tag_name": "v0.21.3-sync.35",
                  "body": "## What's Changed\n* Already installed version should be excluded"
                },
                {
                  "tag_name": "v0.21.3-sync.34",
                  "body": "## What's Changed\n* Older version should be excluded"
                }
              ]
            }
        """.trimIndent()

        // Jumping from .35 -> .40 should include .40, .39, .38, .37, .36 in descending order and exclude .35 / .34
        val jumpUpdate = AppUpdateStaticFeedParser.resolveFeedResult(
            feedJson = multiReleaseFeed,
            repository = "glc-works/mihon-sync",
            isNightly = false,
            currentCommitCount = 100,
            currentVersionName = "0.21.3-sync.35",
            supportedAbis = listOf("arm64-v8a"),
        ) as GetApplicationRelease.Result.NewUpdate

        jumpUpdate.release.info shouldBe """
            ## v0.21.3-sync.40
            * Unified Sources & Multi-Source Search by @dev in https://github.com/glc-works/mihon-sync/pull/67

            ## v0.21.3-sync.39
            * Add Library Duplicate Detector

            ## v0.21.3-sync.38
            * Fix Reader Settings bottom sheet

            ## v0.21.3-sync.37
            * Batch source migration overhaul

            ## v0.21.3-sync.36
            * Port upstream Mihon improvements

            **Full Changelog**: https://github.com/glc-works/mihon-sync/compare/v0.21.3-sync.35...v0.21.3-sync.40
        """.trimIndent()

        // Single-version jump (.39 -> .40) keeps the original single-release body untouched
        val singleStepUpdate = AppUpdateStaticFeedParser.resolveFeedResult(
            feedJson = multiReleaseFeed,
            repository = "glc-works/mihon-sync",
            isNightly = false,
            currentCommitCount = 100,
            currentVersionName = "0.21.3-sync.39",
            supportedAbis = listOf("arm64-v8a"),
        ) as GetApplicationRelease.Result.NewUpdate

        singleStepUpdate.release.info shouldBe
            "## What's Changed\n* Unified Sources & Multi-Source Search by @dev in " +
            "https://github.com/glc-works/mihon-sync/pull/67\n\n\n" +
            "**Full Changelog**: https://github.com/glc-works/mihon-sync/compare/v0.21.3-sync.39...v0.21.3-sync.40"
    }

    @Test
    fun `ReleaseServiceImpl standard universal fallback ignores clean and nogms APKs`() {
        val assets = listOf(
            tachiyomi.data.release.GitHubAsset(
                name = "mihon-sync-v0.21.3-sync.62-arm64-v8a.apk",
                downloadLink = "https://example.com/arm64.apk",
            ),
            tachiyomi.data.release.GitHubAsset(
                name = "mihon-sync-v0.21.3-sync.62-universal.apk",
                downloadLink = "https://example.com/universal.apk",
            ),
            tachiyomi.data.release.GitHubAsset(
                name = "mihon-sync-v0.21.3-sync.62-nogms_universal.apk",
                downloadLink = "https://example.com/nogms_universal.apk",
            ),
            tachiyomi.data.release.GitHubAsset(
                name = "mihon-sync-v0.21.3-sync.62-clean_universal.apk",
                downloadLink = "https://example.com/clean_universal.apk",
            ),
        )

        tachiyomi.data.release.ReleaseServiceImpl.resolveDownloadLink(
            assets = assets,
            isFoss = false,
            primaryAbi = "x86_64",
        ) shouldBe "https://example.com/universal.apk"

        tachiyomi.data.release.ReleaseServiceImpl.resolveDownloadLink(
            assets = assets,
            isFoss = false,
            primaryAbi = "arm64-v8a",
        ) shouldBe "https://example.com/arm64.apk"
    }

    @Test
    fun `AppUpdateResumePolicy fails fast on permanent 4xx HTTP errors but retries 429 and IO drops`() {
        AppUpdateResumePolicy.isTransientNetworkError(java.io.IOException("HTTP 404")) shouldBe false
        AppUpdateResumePolicy.isTransientNetworkError(java.io.IOException("HTTP 403")) shouldBe false
        AppUpdateResumePolicy.isTransientNetworkError(java.io.IOException("HTTP 429")) shouldBe true
        AppUpdateResumePolicy.isTransientNetworkError(java.io.IOException("HTTP 503")) shouldBe true
        AppUpdateResumePolicy.isTransientNetworkError(java.io.EOFException("unexpected EOF")) shouldBe true
    }
}
