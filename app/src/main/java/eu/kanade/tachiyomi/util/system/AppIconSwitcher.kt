package eu.kanade.tachiyomi.util.system

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import eu.kanade.tachiyomi.R
import mihon.i18n.fork.R as ForkR

enum class AppIconPreset(
    val id: String,
    val aliasClassName: String,
    @param:StringRes val labelRes: Int,
    @param:DrawableRes val previewRes: Int,
) {
    DEFAULT(
        id = "default",
        aliasClassName = "eu.kanade.tachiyomi.ui.main.MainActivityAliasDefault",
        labelRes = ForkR.string.app_icon_default,
        previewRes = R.drawable.ic_launcher_preset_default_preview,
    ),
    INK(
        id = "ink",
        aliasClassName = "eu.kanade.tachiyomi.ui.main.MainActivityAliasInk",
        labelRes = ForkR.string.app_icon_ink,
        previewRes = R.drawable.ic_launcher_preset_ink_preview,
    ),
    CREAM(
        id = "cream",
        aliasClassName = "eu.kanade.tachiyomi.ui.main.MainActivityAliasCream",
        labelRes = ForkR.string.app_icon_cream,
        previewRes = R.drawable.ic_launcher_preset_cream_preview,
    ),
    GOLD(
        id = "gold",
        aliasClassName = "eu.kanade.tachiyomi.ui.main.MainActivityAliasGold",
        labelRes = ForkR.string.app_icon_gold,
        previewRes = R.drawable.ic_launcher_preset_gold_preview,
    ),
    NAVY(
        id = "navy",
        aliasClassName = "eu.kanade.tachiyomi.ui.main.MainActivityAliasNavy",
        labelRes = ForkR.string.app_icon_navy,
        previewRes = R.drawable.ic_launcher_preset_navy_preview,
    ),
    KUMO(
        id = "kumo",
        aliasClassName = "eu.kanade.tachiyomi.ui.main.MainActivityAliasKumo",
        labelRes = ForkR.string.app_icon_kumo,
        previewRes = R.drawable.ic_launcher_preset_kumo_preview,
    ),
    BOOKWORM(
        id = "bookworm",
        aliasClassName = "eu.kanade.tachiyomi.ui.main.MainActivityAliasBookworm",
        labelRes = ForkR.string.app_icon_bookworm,
        previewRes = R.drawable.ic_launcher_preset_bookworm_preview,
    ),
    NIGHT(
        id = "night",
        aliasClassName = "eu.kanade.tachiyomi.ui.main.MainActivityAliasNight",
        labelRes = ForkR.string.app_icon_night,
        previewRes = R.drawable.ic_launcher_preset_night_preview,
    ),
    ;

    companion object {
        fun fromId(raw: String?): AppIconPreset {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.id == clean } ?: DEFAULT
        }
    }
}

object AppIconSwitcher {
    internal fun resolveComponentPlan(target: AppIconPreset): List<Pair<AppIconPreset, Boolean>> {
        // Enable the target first so the launcher never sees zero enabled entry points.
        return listOf(target to true) + AppIconPreset.entries.filter { it != target }.map { it to false }
    }

    fun currentPreset(context: Context): AppIconPreset {
        val pm = context.packageManager
        val pkg = context.packageName
        for (preset in AppIconPreset.entries) {
            val state = pm.getComponentEnabledSetting(ComponentName(pkg, preset.aliasClassName))
            if (state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                return preset
            }
        }
        return AppIconPreset.DEFAULT
    }

    fun applyPreset(context: Context, preset: AppIconPreset): Boolean {
        val pm = context.packageManager
        val pkg = context.packageName
        return runCatching {
            for ((item, enable) in resolveComponentPlan(preset)) {
                val component = ComponentName(pkg, item.aliasClassName)
                val currentState = pm.getComponentEnabledSetting(component)
                val effectivelyEnabled = when (currentState) {
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> false
                    else -> item == AppIconPreset.DEFAULT
                }
                if (effectivelyEnabled == enable) continue
                val newState = if (enable) {
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                } else {
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                }
                pm.setComponentEnabledSetting(
                    component,
                    newState,
                    PackageManager.DONT_KILL_APP,
                )
            }
            true
        }.getOrDefault(false)
    }
}
