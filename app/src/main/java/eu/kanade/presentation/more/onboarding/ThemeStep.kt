package eu.kanade.presentation.more.onboarding

import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import eu.kanade.presentation.more.settings.widget.AppThemeModePreferenceWidget
import eu.kanade.presentation.more.settings.widget.AppThemePreferenceWidget
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Check
import mihon.icons.materialsymbols.rounded.Public
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.util.collectAsState
import androidx.compose.ui.res.stringResource as androidStringResource
import mihon.i18n.fork.R as ForkR

internal class ThemeStep : OnboardingStep {

    override val isComplete: Boolean = true

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val uiPreferences = remember { context.appGraph.uiPreferences }
        val themeModePref = uiPreferences.themeMode
        val themeMode by themeModePref.collectAsState()

        val appThemePref = uiPreferences.appTheme
        val appTheme by appThemePref.collectAsState()

        val amoledPref = uiPreferences.themeDarkAmoled
        val amoled by amoledPref.collectAsState()

        // FORK -->
        val activeTag = remember {
            AppCompatDelegate.getApplicationLocales().get(0)?.toLanguageTag()
                ?.takeIf { it.isNotBlank() }
                ?: java.util.Locale.getDefault().toLanguageTag()
        }
        var selectedLanguage by remember(activeTag) { mutableStateOf(activeTag) }
        // <-- FORK

        Column {
            // FORK -->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = MaterialTheme.padding.small, bottom = MaterialTheme.padding.extraSmall),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.Public,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = androidStringResource(ForkR.string.onboarding_language_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                LazyRow(
                    contentPadding = PaddingValues(horizontal = MaterialTheme.padding.medium),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(
                        items = OnboardingStorageHelper.ONBOARDING_LANGUAGE_OPTIONS,
                        key = { it.tag },
                    ) { option ->
                        val isSelected = matchesLanguageOption(selectedLanguage, option.tag)
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                selectedLanguage = option.tag
                                AppCompatDelegate.setApplicationLocales(
                                    LocaleListCompat.forLanguageTags(option.tag),
                                )
                            },
                            label = { Text(option.nativeLabel) },
                            leadingIcon = if (isSelected) {
                                {
                                    Icon(
                                        imageVector = MaterialSymbols.Rounded.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            } else {
                                null
                            },
                        )
                    }
                }
            }
            // <-- FORK

            AppThemeModePreferenceWidget(
                value = themeMode,
                onItemClick = { themeModePref.set(it) },
            )

            AppThemePreferenceWidget(
                value = appTheme,
                amoled = amoled,
                onItemClick = { appThemePref.set(it) },
            )
        }
    }
}

internal fun matchesLanguageOption(selectedTag: String, optionTag: String): Boolean {
    val selected = selectedTag.trim().replace('_', '-')
    val option = optionTag.trim().replace('_', '-')
    if (selected.isEmpty() || option.isEmpty()) return false
    if (selected.equals(option, ignoreCase = true)) return true

    val selLower = selected.lowercase()
    val optLower = option.lowercase()
    return when (optLower) {
        "id" -> selLower == "in" || selLower.startsWith("id-") || selLower.startsWith("in-")
        "zh-cn" -> selLower.startsWith("zh-cn") || selLower.startsWith("zh-hans") || selLower == "zh"
        "zh-tw" -> selLower.startsWith("zh-tw") || selLower.startsWith("zh-hant") || selLower.startsWith("zh-hk")
        else -> selLower.startsWith("$optLower-")
    }
}
