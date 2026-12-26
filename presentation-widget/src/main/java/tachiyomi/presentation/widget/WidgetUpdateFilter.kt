package tachiyomi.presentation.widget

import tachiyomi.domain.updates.model.UpdatesWithRelations

fun interface WidgetUpdateFilter {
    suspend fun filterVisible(updates: List<UpdatesWithRelations>): List<UpdatesWithRelations>
}
