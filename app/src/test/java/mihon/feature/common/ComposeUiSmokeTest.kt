package mihon.feature.common

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mikepenz.markdown.model.parseMarkdown
import eu.kanade.presentation.more.NewUpdateScreen
import eu.kanade.presentation.more.settings.screen.browse.components.ExtensionStoresContent
import eu.kanade.tachiyomi.ui.more.NewUpdateScreenModel
import mihon.domain.extension.model.ExtensionStore
import mihon.feature.library.MissingSourceGroup
import mihon.feature.library.MissingSourcesReport
import mihon.feature.library.SourceAssistantBanner
import mihon.feature.sync.MoreAccountSyncCard
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.RocketLaunch
import mihon.sync.model.SyncBackendType
import mihon.sync.model.SyncStatus
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tachiyomi.presentation.core.screens.InfoScreen

/**
 * Robolectric + Compose UI layout smoke tests that actually compose and measure critical screens
 * with real layout constraints so runtime Compose crashes (such as nested verticalScroll inside
 * InfoScreen / LazyColumn) fail CI immediately instead of slipping into releases.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ComposeUiSmokeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun infoScreenMeasuresTallMultiCardContentWithoutNestedScrollCrash() {
        composeRule.setContent {
            MaterialTheme {
                InfoScreen(
                    icon = MaterialSymbols.Rounded.RocketLaunch,
                    headingText = "Getting started",
                    subtitleText = "Before you begin",
                    acceptText = "Finish",
                    onAcceptClick = {},
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MsyncDesignTokens.ScreenHorizontalPadding),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        repeat(10) { idx ->
                            MsyncCard(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = "Onboarding card #$idx",
                                    modifier = Modifier.padding(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithText("Getting started").assertIsDisplayed()
        composeRule.onNodeWithText("Onboarding card #0").assertIsDisplayed()
    }

    @Test
    fun sourceAssistantBannerOffersInstallingBeforeMigrating() {
        composeRule.setContent {
            MaterialTheme {
                SourceAssistantBanner(
                    report = MissingSourcesReport(
                        groups = listOf(MissingSourceGroup(1L, "Asura Scans", listOf(1L, 2L), listOf("Title"))),
                        totalMissingManga = 2,
                    ),
                    canInstallExtensions = true,
                    onOpenAssistant = {},
                    onDismiss = {},
                )
            }
        }

        composeRule
            .onNodeWithText("Missing 1 source(s) in this app. Install their extensions to use the titles again.")
            .assertIsDisplayed()
    }

    @Test
    fun sourceAssistantBannerHighlightsUntrustedInstalledExtensions() {
        composeRule.setContent {
            MaterialTheme {
                SourceAssistantBanner(
                    report = MissingSourcesReport(
                        groups = listOf(MissingSourceGroup(1L, "Asura Scans", listOf(1L, 2L), listOf("Title"))),
                        totalMissingManga = 2,
                    ),
                    canInstallExtensions = true,
                    untrustedExtensionCount = 3,
                    onOpenAssistant = {},
                    onDismiss = {},
                )
            }
        }

        composeRule
            .onNodeWithText("3 installed extension(s) just need to be trusted in this app.")
            .assertIsDisplayed()
    }

    @Test
    fun installMissingExtensionsBannerSupportsInstallAndDismiss() {
        var installed = false
        var dismissed = false
        composeRule.setContent {
            MaterialTheme {
                mihon.feature.extension.InstallMissingExtensionsBanner(
                    count = 2,
                    onInstall = { installed = true },
                    onDismiss = { dismissed = true },
                )
            }
        }

        composeRule.onNodeWithText("Install all missing").performClick()
        assertTrue(installed)
        composeRule.onNodeWithContentDescription("Dismiss").performClick()
        assertTrue(dismissed)
    }

    @Test
    fun moreAccountSyncCardRendersFreeSignupAndSignInActions() {
        var signedIn = false
        var signedUp = false

        composeRule.setContent {
            MaterialTheme {
                MoreAccountSyncCard(
                    status = SyncStatus(
                        backend = SyncBackendType.NONE,
                        isSyncing = false,
                    ),
                    onClickSignInGlc = { signedIn = true },
                    onClickSignUpGlc = { signedUp = true },
                    onClickSyncNow = {},
                    onClickOpenSyncSettings = {},
                )
            }
        }

        composeRule.onNodeWithText("Sign in").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Sign up free").assertIsDisplayed().performClick()
        assertTrue("Expected Sign in click callback", signedIn)
        assertTrue("Expected Sign up free click callback", signedUp)
    }

    @Test
    fun newUpdateScreenRendersLazyMultiVersionReleaseNotesWithoutCrash() {
        val parsed = parseMarkdown(
            content = """
                ## v0.21.3-sync.50
                - 1-tap free GL ID (500 MB) signup
                - Compose UI smoke tests in CI

                ## v0.21.3-sync.49
                - Fix onboarding nested scroll crash
            """.trimIndent(),
            flavour = GFMFlavourDescriptor(),
        )

        composeRule.setContent {
            MaterialTheme {
                NewUpdateScreen(
                    versionName = "v0.21.3-sync.50",
                    releaseNotes = parsed,
                    stage = NewUpdateScreenModel.Stage.Available,
                    downloadProgress = { 0 },
                    onOpenInBrowser = {},
                    onAcceptUpdate = {},
                    onRejectUpdate = {},
                    onSkipUpdate = {},
                    currentVersionName = "v0.21.3-sync.49",
                )
            }
        }

        composeRule.onNodeWithText("v0.21.3-sync.49 → v0.21.3-sync.50").assertIsDisplayed()
    }

    @Test
    fun extensionStoresContentRendersMsyncCardsForGithubAndCustomHosts() {
        val stores = listOf(
            ExtensionStore(
                indexUrl = "https://raw.githubusercontent.com/glc-works/msync-plugins/main/index.min.json",
                name = "GLC Portable Plugins",
                badgeLabel = "GLC",
                signingKey = "abc",
                contact = ExtensionStore.Contact(
                    website = "https://github.com/glc-works/msync-plugins",
                    discord = null,
                ),
                isLegacy = false,
                extensionListUrl = null,
                iconUrl = null,
            ),
            ExtensionStore(
                indexUrl = "https://plugins.example.org/index.min.json",
                name = "Custom Host Repo",
                badgeLabel = "EX",
                signingKey = "def",
                contact = ExtensionStore.Contact(
                    website = "https://example.org",
                    discord = null,
                ),
                isLegacy = false,
                extensionListUrl = null,
                iconUrl = null,
            ),
        )

        composeRule.setContent {
            MaterialTheme {
                ExtensionStoresContent(
                    repos = stores,
                    lazyListState = rememberLazyListState(),
                    paddingValues = PaddingValues(16.dp),
                    onCopy = {},
                    onOpenWebsite = {},
                    onOpenDiscord = {},
                    onClickDelete = {},
                )
            }
        }

        composeRule.onNodeWithText("GLC Portable Plugins").assertIsDisplayed()
        composeRule.onNodeWithText("Custom Host Repo").assertIsDisplayed()
    }

    @Test
    fun coverThemeExtractorAnimatedDynamicSchemeComposesInDarkAmoledAndLightModes() {
        val seed = 0xFFD93848.toInt()
        composeRule.setContent {
            val baseDark = androidx.compose.material3.darkColorScheme()
            val target = mihon.feature.manga.CoverThemeExtractor.applyAccentToScheme(
                base = baseDark,
                accentArgb = seed,
                isAmoled = true,
            )
            val animated = mihon.feature.manga.CoverThemeExtractor.rememberAnimatedColorScheme(
                target = target,
                reducedMotion = false,
            )
            MaterialTheme(colorScheme = animated) {
                Text(text = "Cover-themed Manga Header")
            }
        }

        composeRule.onNodeWithText("Cover-themed Manga Header").assertIsDisplayed()
    }

    @Test
    fun communityOptInAndAuthPromptCardsTriggerEnableSignInAndFreeSignUpCallbacks() {
        var enabled = false
        var signedIn = false
        var signedUp = false

        composeRule.setContent {
            MaterialTheme {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    eu.kanade.presentation.manga.components.CommunityOptInCard(
                        onEnable = { enabled = true },
                    )
                    eu.kanade.presentation.manga.components.CommunityAuthPromptCard(
                        onSignIn = { signedIn = true },
                        onSignUp = { signedUp = true },
                    )
                }
            }
        }

        composeRule.onNodeWithText("Enable community").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Sign up free").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Sign in").assertIsDisplayed().performClick()
        assertTrue("Expected Enable community callback", enabled)
        assertTrue("Expected Sign up free callback", signedUp)
        assertTrue("Expected Sign in callback", signedIn)
    }

    @Test
    fun communityCommentCardHandlesSpoilerRevealVoteAndOwnDelete() {
        var revealed = false
        var voted = false
        var deleted = false

        composeRule.setContent {
            MaterialTheme {
                eu.kanade.presentation.manga.components.CommunityCommentCard(
                    comment = mihon.feature.social.CloudComment(
                        id = "cmt_1",
                        workId = "wrk_1",
                        chapterNumber = 42.0,
                        authorHandle = "dexa",
                        body = "Secret plot twist",
                        isSpoiler = true,
                        likeCount = 9,
                        viewerLiked = false,
                        isOwn = true,
                    ),
                    isRevealed = false,
                    isReported = false,
                    canInteract = true,
                    onRevealSpoiler = { revealed = true },
                    onToggleVote = { voted = true },
                    onDelete = { deleted = true },
                    onReport = {},
                )
            }
        }

        composeRule.onNodeWithText("dexa").assertIsDisplayed()
        composeRule.onNodeWithText("Ch. 42").assertIsDisplayed()
        composeRule.onNodeWithText("Spoiler · Tap to reveal").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("9").assertIsDisplayed().performClick()
        composeRule.onNodeWithContentDescription("More options").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Delete").assertIsDisplayed().performClick()
        assertTrue("Expected spoiler reveal callback", revealed)
        assertTrue("Expected upvote toggle callback", voted)
        assertTrue("Expected own comment delete callback", deleted)
    }

    @Test
    fun communityCommentComposerAndSortFilterBarInteractCleanly() {
        var spoilerToggled = false
        var submitted = false
        var sortSwitched = false

        composeRule.setContent {
            MaterialTheme {
                Column(modifier = Modifier.fillMaxWidth()) {
                    eu.kanade.presentation.manga.components.CommunityCommentComposer(
                        draft = "Great chapter!",
                        onDraftChange = {},
                        placeholder = "Post your comment…",
                        avatarHandle = "dexa",
                        markSpoiler = false,
                        onToggleSpoiler = { spoilerToggled = true },
                        isSubmitting = false,
                        onSubmit = { submitted = true },
                        chapterInput = "",
                        onChapterInputChange = {},
                    )
                    eu.kanade.presentation.manga.components.CommunitySortFilterBar(
                        sortMode = mihon.feature.social.CloudCommentSort.TOP,
                        onSortChange = { sortSwitched = true },
                        chapterFilter = "",
                        onChapterFilterChange = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText("Tag Ch.").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Spoiler").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Post").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Top").assertIsDisplayed()
        composeRule.onNodeWithText("Newest").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Filter Ch.").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Filter by chapter #").assertIsDisplayed()

        assertTrue("Expected spoiler toggle callback", spoilerToggled)
        assertTrue("Expected submit callback", submitted)
        assertTrue("Expected sort switch callback", sortSwitched)
    }

    @Test
    fun chapterTransitionShowsCommentsButtonOnlyOnNextTransitionForFinishedChapter() {
        var openedChapter: Double? = -1.0
        val finished = eu.kanade.tachiyomi.ui.reader.model.ReaderChapter(
            tachiyomi.domain.chapter.model.Chapter.create().copy(
                id = 1L,
                mangaId = 1L,
                url = "/ch/42",
                name = "Chapter 42",
                number = "42",
            ),
        )
        val next = eu.kanade.tachiyomi.ui.reader.model.ReaderChapter(
            tachiyomi.domain.chapter.model.Chapter.create().copy(
                id = 2L,
                mangaId = 1L,
                url = "/ch/43",
                name = "Chapter 43",
                number = "43",
            ),
        )

        composeRule.setContent {
            MaterialTheme {
                Column(modifier = Modifier.fillMaxWidth()) {
                    eu.kanade.presentation.reader.ChapterTransition(
                        transition = eu.kanade.tachiyomi.ui.reader.model.ChapterTransition.Next(finished, next),
                        currChapterDownloaded = false,
                        goingToChapterDownloaded = false,
                        onOpenComments = { openedChapter = it },
                    )
                    eu.kanade.presentation.reader.ChapterTransition(
                        transition = eu.kanade.tachiyomi.ui.reader.model.ChapterTransition.Prev(next, finished),
                        currChapterDownloaded = false,
                        goingToChapterDownloaded = false,
                        onOpenComments = { openedChapter = 999.0 },
                    )
                }
            }
        }

        composeRule.onNodeWithText("Ch. 42 comments").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Ch. 43 comments").assertDoesNotExist()
        org.junit.Assert.assertEquals(42.0, openedChapter)
    }

    @Test
    fun mangaDetailTabsQuickFiltersAndExpandToggleWorkCleanly() {
        var pickedTab: eu.kanade.presentation.manga.components.MangaDetailSectionTab? = null
        var pickedFilter: mihon.feature.manga.ChapterQuickFilter? = null
        var expandToggled = false
        var pickedSimilar: String? = null

        composeRule.setContent {
            MaterialTheme {
                Column(modifier = Modifier.fillMaxWidth()) {
                    eu.kanade.presentation.manga.components.MangaDetailTabBar(
                        selectedTab = eu.kanade.presentation.manga.components.MangaDetailSectionTab.CHAPTERS,
                        enabled = true,
                        onSelectTab = { pickedTab = it },
                    )
                    eu.kanade.presentation.manga.components.ChapterHeader(
                        enabled = true,
                        chapterCount = 240,
                        missingChapterCount = 0,
                        onClick = {},
                        readingProgress = mihon.feature.manga.MangaReadingProgress(totalCount = 240, readCount = 228),
                        quickFilter = mihon.feature.manga.ChapterQuickFilter.ALL,
                        onSelectQuickFilter = { pickedFilter = it },
                    )
                    eu.kanade.presentation.manga.components.MangaChaptersExpandToggle(
                        isExpanded = false,
                        totalChapterCount = 240,
                        onToggle = { expandToggled = true },
                    )
                    eu.kanade.presentation.manga.components.MangaSimilarGridContent(
                        recommendations = listOf(
                            mihon.feature.manga.MangaRecommendation(
                                id = 101,
                                title = "Omniscient Reader",
                                coverUrl = null,
                                meanScore = 88,
                            ),
                        ),
                        isLoading = false,
                        onRecommendationClick = { pickedSimilar = it },
                    )
                }
            }
        }

        composeRule.onNodeWithText("Chapters").assertIsDisplayed()
        composeRule.onNodeWithText("240").assertDoesNotExist()
        composeRule.onNodeWithText("240 chapters").assertIsDisplayed()
        composeRule.onNodeWithText("Community").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        org.junit.Assert.assertEquals(
            eu.kanade.presentation.manga.components.MangaDetailSectionTab.COMMUNITY,
            pickedTab,
        )
        composeRule.onNodeWithText("Similar").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        org.junit.Assert.assertEquals(
            eu.kanade.presentation.manga.components.MangaDetailSectionTab.SIMILAR,
            pickedTab,
        )
        composeRule.onNodeWithText("Unread (12)").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        org.junit.Assert.assertEquals(mihon.feature.manga.ChapterQuickFilter.UNREAD, pickedFilter)
        composeRule.onNodeWithText("Latest").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        org.junit.Assert.assertEquals(mihon.feature.manga.ChapterQuickFilter.LATEST, pickedFilter)
        composeRule.onNodeWithText("Show all 240 chapters").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue("Expected expand toggle callback", expandToggled)
        composeRule.onNodeWithText("Omniscient Reader").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        org.junit.Assert.assertEquals("Omniscient Reader", pickedSimilar)
    }
}
