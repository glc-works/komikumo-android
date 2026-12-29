package eu.kanade.tachiyomi.ui.more

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import eu.kanade.presentation.more.onboarding.CatalogConsentDetails
import mihon.app.di.appGraph
import mihon.core.navigation.LocalNavigator
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.CollectionsBookmark
import tachiyomi.presentation.core.screens.InfoScreen
import mihon.i18n.fork.R as ForkR

/** Asks people who finished onboarding before it had the Smart Library Normalization question. */
@Composable
fun CatalogConsentScreen() {
    val context = LocalContext.current
    val navigator = LocalNavigator.current

    val answer: (Boolean) -> Unit = { accepted ->
        context.appGraph.syncPreferences.communityCatalogEnabled.set(accepted)
        navigator.pop()
    }

    // Leaving without choosing counts as a no.
    BackHandler { answer(false) }

    InfoScreen(
        icon = MaterialSymbols.Rounded.CollectionsBookmark,
        headingText = stringResource(ForkR.string.onboarding_normalize_title),
        subtitleText = stringResource(ForkR.string.onboarding_normalize_why),
        acceptText = stringResource(ForkR.string.onboarding_normalize_yes),
        onAcceptClick = { answer(true) },
        rejectText = stringResource(ForkR.string.onboarding_normalize_no),
        onRejectClick = { answer(false) },
    ) {
        CatalogConsentDetails()
    }
}
