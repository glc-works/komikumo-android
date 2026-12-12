package eu.kanade.presentation.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import eu.kanade.presentation.components.AdaptiveSheet
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import mihon.feature.common.MihonHapticKind
import mihon.feature.common.rememberMihonHaptics
import mihon.feature.reader.ReaderDisplayPresets
import mihon.feature.reader.ReaderEyeComfortPreset
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.roundedfilled.PlayArrow
import tachiyomi.presentation.core.util.collectAsState
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.ui.res.stringResource as androidStringResource
import mihon.i18n.fork.R as ForkR

@Composable
fun ReaderQuickDisplaySheet(
    readerPreferences: ReaderPreferences,
    onShowMenus: () -> Unit,
    onHideMenus: () -> Unit,
    onDismissRequest: () -> Unit,
    onStartAutoScroll: (() -> Unit)? = null,
) {
    val haptics = rememberMihonHaptics()
    val customBrightness by readerPreferences.customBrightness.collectAsState()
    val customBrightnessValue by readerPreferences.customBrightnessValue.collectAsState()
    val colorFilterEnabled by readerPreferences.colorFilter.collectAsState()
    val colorFilterValue by readerPreferences.colorFilterValue.collectAsState()
    val autoScrollEnabled by readerPreferences.autoScroll.collectAsState()
    val autoScrollInterval by readerPreferences.autoScrollInterval.collectAsState()

    val activePreset = ReaderDisplayPresets.detectPreset(
        colorFilterEnabled = colorFilterEnabled,
        colorFilterValue = colorFilterValue,
    )
    val filterIntensity = ReaderDisplayPresets.extractIntensityPercent(colorFilterValue)
        .coerceIn(ReaderDisplayPresets.MIN_INTENSITY_PERCENT, ReaderDisplayPresets.MAX_INTENSITY_PERCENT)

    AdaptiveSheet(
        onDismissRequest = {
            onDismissRequest()
            onShowMenus()
        },
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        LaunchedEffect(Unit) {
            // Keep background page crystal-clear so brightness & warmth changes preview live
            window?.setDimAmount(0f)
            onHideMenus()
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = androidStringResource(ForkR.string.reader_quick_display_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )

            // 1. Brightness controls
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = androidStringResource(ForkR.string.reader_quick_brightness_label),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                        )
                        val brightnessLabel = when {
                            !customBrightness || customBrightnessValue == 0 ->
                                androidStringResource(ForkR.string.reader_quick_brightness_system)
                            customBrightnessValue < 0 ->
                                androidStringResource(
                                    ForkR.string.reader_quick_brightness_dim,
                                    abs(customBrightnessValue),
                                )
                            else -> "$customBrightnessValue%"
                        }
                        Text(
                            text = brightnessLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (customBrightness && customBrightnessValue != 0) {
                        TextButton(
                            onClick = {
                                haptics(MihonHapticKind.CHIP_TOGGLE)
                                readerPreferences.customBrightnessValue.set(0)
                                readerPreferences.customBrightness.set(false)
                            },
                        ) {
                            Text(text = androidStringResource(ForkR.string.reader_quick_brightness_system))
                        }
                    }
                    Switch(
                        checked = customBrightness,
                        onCheckedChange = { enabled ->
                            haptics(MihonHapticKind.CHIP_TOGGLE)
                            readerPreferences.customBrightness.set(enabled)
                        },
                    )
                }

                Slider(
                    value = if (customBrightness) customBrightnessValue.toFloat() else 0f,
                    onValueChange = { raw ->
                        val rounded = raw.roundToInt().coerceIn(-75, 100)
                        if (!customBrightness) {
                            readerPreferences.customBrightness.set(true)
                        }
                        readerPreferences.customBrightnessValue.set(rounded)
                    },
                    valueRange = -75f..100f,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            HorizontalDivider()

            // 2. Eye-Comfort Warmth presets
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = androidStringResource(ForkR.string.reader_quick_eye_comfort_label),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val presetEntries = listOf(
                        ReaderEyeComfortPreset.OFF to ForkR.string.reader_eye_comfort_off,
                        ReaderEyeComfortPreset.WARM_PAPER to ForkR.string.reader_eye_comfort_warm_paper,
                        ReaderEyeComfortPreset.AMBER_NIGHT to ForkR.string.reader_eye_comfort_amber_night,
                        ReaderEyeComfortPreset.SOFT_DIM to ForkR.string.reader_eye_comfort_soft_dim,
                    )
                    presetEntries.forEach { (preset, labelRes) ->
                        val selected = activePreset == preset
                        FilterChip(
                            selected = selected,
                            onClick = {
                                haptics(MihonHapticKind.CHIP_TOGGLE)
                                if (preset == ReaderEyeComfortPreset.OFF) {
                                    readerPreferences.colorFilter.set(false)
                                } else {
                                    readerPreferences.colorFilterMode.set(preset.preferredBlendModeIndex)
                                    readerPreferences.colorFilterValue.set(
                                        ReaderDisplayPresets.buildColorArgb(preset),
                                    )
                                    readerPreferences.colorFilter.set(true)
                                }
                            },
                            label = { Text(text = androidStringResource(labelRes)) },
                            leadingIcon = if (preset != ReaderEyeComfortPreset.OFF) {
                                {
                                    Box(
                                        modifier = Modifier
                                            .size(12.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFF000000.toInt() or preset.rgbHex)),
                                    )
                                }
                            } else {
                                null
                            },
                        )
                    }
                    if (activePreset == ReaderEyeComfortPreset.CUSTOM) {
                        FilterChip(
                            selected = true,
                            onClick = {},
                            label = { Text(text = androidStringResource(ForkR.string.reader_eye_comfort_custom)) },
                        )
                    }
                }

                AnimatedVisibility(visible = colorFilterEnabled) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = androidStringResource(ForkR.string.reader_eye_comfort_intensity, filterIntensity),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Slider(
                            value = filterIntensity.toFloat(),
                            onValueChange = { raw ->
                                val pct = raw.roundToInt().coerceIn(
                                    ReaderDisplayPresets.MIN_INTENSITY_PERCENT,
                                    ReaderDisplayPresets.MAX_INTENSITY_PERCENT,
                                )
                                readerPreferences.colorFilterValue.set(
                                    ReaderDisplayPresets.withIntensityPercent(colorFilterValue, pct),
                                )
                            },
                            valueRange = INTENSITY_RANGE,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            HorizontalDivider()

            // 3. Auto-Scroll Quick Toggle & Speed
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = androidStringResource(ForkR.string.reader_quick_autoscroll_label),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = androidStringResource(ForkR.string.reader_quick_autoscroll_summary),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = autoScrollEnabled,
                        onCheckedChange = { enabled ->
                            haptics(MihonHapticKind.CHIP_TOGGLE)
                            readerPreferences.autoScroll.set(enabled)
                        },
                    )
                }

                AnimatedVisibility(visible = autoScrollEnabled) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val speedPresets = listOf(
                                AUTO_SCROLL_PRESET_FAST to ForkR.string.reader_quick_autoscroll_preset_fast,
                                AUTO_SCROLL_PRESET_MEDIUM to ForkR.string.reader_quick_autoscroll_preset_medium,
                                AUTO_SCROLL_PRESET_SLOW to ForkR.string.reader_quick_autoscroll_preset_slow,
                            )
                            speedPresets.forEach { (seconds, labelRes) ->
                                FilterChip(
                                    selected = autoScrollInterval == seconds,
                                    onClick = {
                                        haptics(MihonHapticKind.CHIP_TOGGLE)
                                        readerPreferences.autoScrollInterval.set(seconds)
                                    },
                                    label = { Text(text = androidStringResource(labelRes)) },
                                )
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = androidStringResource(
                                    ForkR.string.reader_quick_autoscroll_speed,
                                    autoScrollInterval,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Slider(
                                value = autoScrollInterval.toFloat(),
                                onValueChange = { raw ->
                                    val next = raw.roundToInt().coerceIn(ReaderPreferences.AUTO_SCROLL_INTERVALS)
                                    readerPreferences.autoScrollInterval.set(next)
                                },
                                valueRange = AUTO_SCROLL_RANGE,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        if (onStartAutoScroll != null) {
                            FilledTonalButton(
                                onClick = {
                                    haptics(MihonHapticKind.ACTION_CONFIRM)
                                    onStartAutoScroll()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.RoundedFilled.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(text = androidStringResource(ForkR.string.reader_quick_autoscroll_start))
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val AUTO_SCROLL_PRESET_FAST = 4
private const val AUTO_SCROLL_PRESET_MEDIUM = 8
private const val AUTO_SCROLL_PRESET_SLOW = 15

private val INTENSITY_RANGE =
    ReaderDisplayPresets.MIN_INTENSITY_PERCENT.toFloat()..ReaderDisplayPresets.MAX_INTENSITY_PERCENT.toFloat()

private val AUTO_SCROLL_RANGE =
    ReaderPreferences.AUTO_SCROLL_INTERVALS.first.toFloat()..ReaderPreferences.AUTO_SCROLL_INTERVALS.last.toFloat()
