package eu.kanade.presentation.more.settings.widget

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.util.system.AppIconPreset
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.roundedfilled.CheckCircle
import tachiyomi.presentation.core.components.material.padding

@Composable
internal fun AppIconPreferenceWidget(
    value: AppIconPreset,
    summary: String? = null,
    onItemClick: (AppIconPreset) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        if (!summary.isNullOrBlank()) {
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(
                    start = PrefsHorizontalPadding,
                    end = PrefsHorizontalPadding,
                    top = MaterialTheme.padding.extraSmall,
                ),
            )
        }
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = PrefsHorizontalPadding, vertical = MaterialTheme.padding.small),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(
                items = AppIconPreset.entries,
                key = { it.id },
            ) { preset ->
                val selected = preset == value
                val shape = RoundedCornerShape(16.dp)
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onItemClick(preset) }
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier.size(64.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = painterResource(preset.previewRes),
                            contentDescription = stringResource(preset.labelRes),
                            modifier = Modifier
                                .size(60.dp)
                                .clip(shape)
                                .then(
                                    if (selected) {
                                        Modifier.border(2.5.dp, MaterialTheme.colorScheme.primary, shape)
                                    } else {
                                        Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
                                    },
                                ),
                        )
                        if (selected) {
                            Surface(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .size(20.dp),
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surface,
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.RoundedFilled.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                    Text(
                        text = stringResource(preset.labelRes),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}
