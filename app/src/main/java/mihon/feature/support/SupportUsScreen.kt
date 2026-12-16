package mihon.feature.support

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import mihon.core.navigation.LocalNavigator
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.OpenInNew
import mihon.icons.materialsymbols.rounded.Public
import mihon.icons.materialsymbols.roundedfilled.VolunteerActivism
import mihon.icons.simpleicons.Github
import mihon.icons.simpleicons.SimpleIcons
import tachiyomi.core.common.Constants
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import androidx.compose.ui.res.stringResource as androidStringResource
import mihon.i18n.fork.R as ForkR

@Composable
fun SupportUsScreen() {
    val navigator = LocalNavigator.current
    val uriHandler = LocalUriHandler.current

    Scaffold(
        topBar = {
            AppBar(
                title = stringResource(MR.strings.label_support_us),
                navigateUp = navigator::pop,
            )
        },
    ) { paddingValues ->
        Column(
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(
                remember(paddingValues) {
                    object : PaddingValues {
                        override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp {
                            return paddingValues.calculateLeftPadding(layoutDirection) +
                                MaterialTheme.padding.medium
                        }

                        override fun calculateTopPadding(): Dp {
                            return 0.dp
                        }

                        override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp {
                            return paddingValues.calculateRightPadding(layoutDirection) +
                                MaterialTheme.padding.medium
                        }

                        override fun calculateBottomPadding(): Dp {
                            return 0.dp
                        }
                    }
                },
            ),
        ) {
            Spacer(modifier = Modifier.height(paddingValues.calculateTopPadding()))

            Text(
                text = androidStringResource(ForkR.string.support_msync_intro),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
            )

            SupportItem(
                icon = MaterialSymbols.RoundedFilled.VolunteerActivism,
                title = androidStringResource(ForkR.string.support_msync_donate_title),
                subtitle = androidStringResource(ForkR.string.support_msync_donate_subtitle),
                onClick = { uriHandler.openUri(Constants.URL_SUPPORT_MSYNC) },
            )
            SupportItem(
                icon = MaterialSymbols.Rounded.Public,
                title = androidStringResource(ForkR.string.support_msync_website_title),
                subtitle = androidStringResource(ForkR.string.support_msync_website_subtitle),
                onClick = { uriHandler.openUri(Constants.URL_WEBSITE) },
            )
            SupportItem(
                icon = SimpleIcons.Github,
                title = androidStringResource(ForkR.string.support_msync_github_title),
                subtitle = androidStringResource(ForkR.string.support_msync_github_subtitle),
                onClick = { uriHandler.openUri(Constants.URL_GITHUB_MSYNC) },
            )

            Spacer(modifier = Modifier.height(MaterialTheme.padding.small))

            Text(
                text = androidStringResource(ForkR.string.support_msync_upstream_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
            )

            SupportItem(
                icon = MaterialSymbols.Rounded.Public,
                title = androidStringResource(ForkR.string.support_msync_upstream_title),
                subtitle = Constants.URL_UPSTREAM_MIHON,
                onClick = { uriHandler.openUri(Constants.URL_UPSTREAM_MIHON) },
            )

            Spacer(modifier = Modifier.height(paddingValues.calculateBottomPadding()))
        }
    }
}

@Composable
private fun SupportItem(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    onClick: () -> Unit,
) {
    Card {
        TextPreferenceWidget(
            title = title,
            subtitle = subtitle,
            icon = icon,
            widget = {
                Icon(
                    imageVector = MaterialSymbols.AutoMirroredRounded.OpenInNew,
                    contentDescription = null,
                )
            },
            onPreferenceClick = onClick,
        )
    }
}
