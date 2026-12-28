package mihon.feature.migration.config

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallExtendedFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEachIndexed
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.presentation.browse.components.SourceIcon
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.tachiyomi.source.isLocalOrStub
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.system.LocaleHelper
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MigrateSearchRoute
import mihon.core.navigation.MigrationListRoute
import mihon.feature.migration.background.MigrationQueue
import mihon.feature.migration.background.MigrationSearch
import mihon.feature.migration.background.MigrationWorker
import mihon.feature.profile.ProfileManager
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.ArrowForward
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.Deselect
import mihon.icons.materialsymbols.rounded.DragHandle
import mihon.icons.materialsymbols.rounded.Search
import mihon.icons.materialsymbols.rounded.SelectAll
import sh.calvin.reorderable.ReorderableCollectionItemScope
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.ReorderableLazyListState
import sh.calvin.reorderable.rememberReorderableLazyListState
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.model.legacyLang
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.Pill
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.util.shouldExpandFAB
import mihon.i18n.fork.R as ForkR

@Composable
fun MigrationConfigScreen(mangaIds: List<Long>) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val scope = rememberCoroutineScope()

    val viewModel = metroViewModel<MigrationConfigViewModel>()
    val state by viewModel.state.collectAsState()

    var migrationSheetOpen by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    fun continueMigration(openSheet: Boolean, extraSearchQuery: String?) {
        val mangaId = mangaIds.singleOrNull()
        when {
            mangaId != null -> navigator.replace(MigrateSearchRoute(mangaId))
            openSheet -> migrationSheetOpen = true
            else -> scope.launch {
                viewModel.startMigration(mangaIds, extraSearchQuery)
                navigator.replace(MigrationListRoute)
            }
        }
    }

    if (state.isLoading) {
        LoadingScreen()
        return
    }

    val normalizedQuery = searchQuery.trim().lowercase()
    val filteredSources = remember(state.sources, normalizedQuery) {
        if (normalizedQuery.isEmpty()) {
            state.sources
        } else {
            state.sources.filter { item ->
                item.source.name.lowercase().contains(normalizedQuery) ||
                    item.source.lang.lowercase().contains(normalizedQuery)
            }
        }
    }
    val hasAnySelectedSource = state.sources.any { it.isSelected }
    val (selectedSources, availableSources) = filteredSources.partition { it.isSelected }
    val showLanguage by remember(state) {
        derivedStateOf {
            state.sources.distinctBy { it.source.lang }.size > 1
        }
    }

    val lazyListState = rememberLazyListState()
    Scaffold(
        topBar = {
            AppBar(
                title = androidx.compose.ui.res.stringResource(ForkR.string.migration_config_title, mangaIds.size),
                navigateUp = navigator::pop,
                scrollBehavior = it,
                actions = {
                    AppBarActions(
                        listOf(
                            AppBar.Action(
                                title = stringResource(MR.strings.migrationConfigScreen_selectAllLabel),
                                icon = MaterialSymbols.Rounded.SelectAll,
                                onClick = { viewModel.toggleSelection(MigrationConfigViewModel.SelectionConfig.All) },
                            ),
                            AppBar.Action(
                                title = stringResource(MR.strings.migrationConfigScreen_selectNoneLabel),
                                icon = MaterialSymbols.Rounded.Deselect,
                                onClick = { viewModel.toggleSelection(MigrationConfigViewModel.SelectionConfig.None) },
                            ),
                            AppBar.OverflowAction(
                                title = stringResource(MR.strings.migrationConfigScreen_selectEnabledLabel),
                                onClick = {
                                    viewModel.toggleSelection(MigrationConfigViewModel.SelectionConfig.Enabled)
                                },
                            ),
                            AppBar.OverflowAction(
                                title = stringResource(MR.strings.migrationConfigScreen_selectPinnedLabel),
                                onClick = {
                                    viewModel.toggleSelection(MigrationConfigViewModel.SelectionConfig.Pinned)
                                },
                            ),
                        ),
                    )
                },
            )
        },
        floatingActionButton = {
            SmallExtendedFloatingActionButton(
                text = { Text(text = stringResource(MR.strings.migrationConfigScreen_continueButtonText)) },
                icon = {
                    Icon(imageVector = MaterialSymbols.AutoMirroredRounded.ArrowForward, contentDescription = null)
                },
                onClick = {
                    if (!hasAnySelectedSource) {
                        context.toast(context.getString(ForkR.string.migration_config_select_source_hint))
                        return@SmallExtendedFloatingActionButton
                    }
                    viewModel.saveSources()
                    continueMigration(openSheet = true, extraSearchQuery = null)
                },
                expanded = lazyListState.shouldExpandFAB(),
            )
        },
    ) { contentPadding ->
        val reorderableState = rememberReorderableLazyListState(lazyListState, contentPadding) { from, to ->
            if (normalizedQuery.isNotEmpty()) return@rememberReorderableLazyListState
            val fromIndex = selectedSources.indexOfFirst { it.id == from.key }
            val toIndex = selectedSources.indexOfFirst { it.id == to.key }
            if (fromIndex == -1 || toIndex == -1) return@rememberReorderableLazyListState
            viewModel.orderSource(fromIndex, toIndex)
        }

        FastScrollLazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = lazyListState,
            contentPadding = contentPadding,
        ) {
            item(key = "source_search_filter") {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = MaterialTheme.padding.medium, vertical = 8.dp)
                        .height(42.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (searchQuery.isEmpty()) {
                                Text(
                                    text = androidx.compose.ui.res.stringResource(
                                        ForkR.string.migration_config_search_placeholder,
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            BasicTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(
                                    color = MaterialTheme.colorScheme.onSurface,
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (searchQuery.isNotEmpty()) {
                            Icon(
                                imageVector = MaterialSymbols.Rounded.Close,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .size(18.dp)
                                    .clickable { searchQuery = "" },
                            )
                        }
                    }
                }
            }

            listOf(selectedSources, availableSources).fastForEachIndexed { listIndex, sources ->
                val selectedSourceList = listIndex == 0
                if (sources.isNotEmpty()) {
                    val headerPrefix = if (selectedSourceList) "selected" else "available"
                    item("$headerPrefix-header") {
                        Text(
                            text = stringResource(
                                resource = if (selectedSourceList) {
                                    MR.strings.migrationConfigScreen_selectedHeader
                                } else {
                                    MR.strings.migrationConfigScreen_availableHeader
                                },
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier
                                .padding(MaterialTheme.padding.medium)
                                .animateItem(),
                        )
                    }
                }
                itemsIndexed(
                    items = sources,
                    key = { _, item -> item.id },
                ) { index, item ->
                    SourceItemContainer(
                        firstItem = index == 0,
                        lastItem = index == (sources.size - 1),
                        source = item,
                        showLanguage = showLanguage,
                        dragEnabled = selectedSourceList && sources.size > 1 && normalizedQuery.isEmpty(),
                        state = reorderableState,
                        key = { if (selectedSourceList) it.id else "available-${it.id}" },
                        onClick = { viewModel.toggleSelection(item.id) },
                    )
                }
            }
        }
    }

    if (migrationSheetOpen) {
        MigrationConfigScreenSheet(
            preferences = viewModel.sourcePreferences,
            onDismissRequest = { migrationSheetOpen = false },
            onStartMigration = { extraSearchQuery ->
                migrationSheetOpen = false
                continueMigration(openSheet = false, extraSearchQuery = extraSearchQuery)
            },
        )
    }
}

@Composable
private fun LazyItemScope.SourceItemContainer(
    firstItem: Boolean,
    lastItem: Boolean,
    source: MigrationSource,
    showLanguage: Boolean,
    dragEnabled: Boolean,
    state: ReorderableLazyListState,
    key: (MigrationSource) -> Any,
    onClick: () -> Unit,
) {
    val shape = remember(firstItem, lastItem) {
        val top = if (firstItem) 12.dp else 0.dp
        val bottom = if (lastItem) 12.dp else 0.dp
        RoundedCornerShape(top, top, bottom, bottom)
    }

    ReorderableItem(
        state = state,
        key = key(source),
        enabled = dragEnabled,
    ) { _ ->
        androidx.compose.material3.Surface(
            shape = shape,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = mihon.feature.common.MsyncDesignTokens.CardTonalElevation,
            modifier = Modifier
                .padding(horizontal = MaterialTheme.padding.medium)
                .animateItem(),
        ) {
            SourceItem(
                source = source,
                showLanguage = showLanguage,
                dragEnabled = dragEnabled,
                scope = this@ReorderableItem,
                onClick = onClick,
            )
        }
    }

    if (!lastItem) {
        HorizontalDivider(modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium))
    }
}

@Composable
private fun SourceItem(
    source: MigrationSource,
    showLanguage: Boolean,
    dragEnabled: Boolean,
    scope: ReorderableCollectionItemScope,
    onClick: () -> Unit,
) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        trailingContent = if (dragEnabled) {
            {
                Icon(
                    imageVector = MaterialSymbols.Rounded.DragHandle,
                    contentDescription = null,
                    modifier = with(scope) {
                        Modifier.draggableHandle()
                    },
                )
            }
        } else {
            null
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SourceIcon(source = source.source)
            Text(
                text = source.name,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            if (showLanguage) {
                Pill(
                    text = LocaleHelper.getShortDisplayName(source.shortLanguage, uppercase = true),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class MigrationConfigViewModel(
    private val context: Context,
    val sourcePreferences: SourcePreferences,
    private val sourceManager: SourceManager,
    private val migrationQueue: MigrationQueue,
    private val profileManager: ProfileManager,
) : ViewModel() {

    val state: StateFlow<MigrationConfigViewModel.State>
        field = MutableStateFlow<MigrationConfigViewModel.State>(State())

    private val sourcesComparator = { includedSources: List<Long> ->
        compareBy<MigrationSource>(
            { !it.isSelected },
            { includedSources.indexOf(it.id) },
            { with(it) { "$name ($shortLanguage)" } },
        )
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            initSources()
            state.update { it.copy(isLoading = false) }
        }
    }

    private fun updateSources(action: (List<MigrationSource>) -> List<MigrationSource>) {
        state.update { state ->
            val updatedSources = action(state.sources)
            val includedSources = updatedSources.mapNotNull { if (!it.isSelected) null else it.id }
            state.copy(sources = updatedSources.sortedWith(sourcesComparator(includedSources)))
        }
        saveSources()
    }

    suspend fun startMigration(mangaIds: List<Long>, extraSearchQuery: String?) {
        migrationQueue.add(
            mangaIds = mangaIds,
            profileId = profileManager.state.value.activeProfileId,
            search = MigrationSearch(
                sourceIds = sourcePreferences.migrationSources.get(),
                extraQuery = extraSearchQuery,
                deepSearch = sourcePreferences.migrationDeepSearchMode.get(),
                prioritizeByChapters = sourcePreferences.migrationPrioritizeByChapters.get(),
                hideUnmatched = sourcePreferences.migrationHideUnmatched.get(),
                hideWithoutUpdates = sourcePreferences.migrationHideWithoutUpdates.get(),
            ),
        )
        MigrationWorker.start(context.workManager)
    }

    private suspend fun initSources() {
        val languages = sourcePreferences.enabledLanguages.get()
        val pinnedSources = sourcePreferences.pinnedSources.get().mapNotNull { it.toLongOrNull() }
        val includedSources = sourcePreferences.migrationSources.get()
        val disabledSources = sourcePreferences.disabledSources.get()
            .mapNotNull { it.toLongOrNull() }
        val sources = sourceManager.getAll()
            .asSequence()
            .filterNot { it.isLocalOrStub() }
            .filter { it.legacyLang in languages }
            .map {
                val source = Source(
                    id = it.id,
                    lang = it.legacyLang,
                    name = it.name,
                    supportsLatest = false,
                    isStub = false,
                )
                MigrationSource(
                    source = source,
                    isSelected = when {
                        includedSources.isNotEmpty() -> source.id in includedSources
                        pinnedSources.isNotEmpty() -> source.id in pinnedSources
                        else -> source.id !in disabledSources
                    },
                )
            }
            .toList()

        state.update { state ->
            state.copy(sources = sources.sortedWith(sourcesComparator(includedSources)))
        }
    }

    fun toggleSelection(id: Long) {
        updateSources { sources ->
            sources.map { source ->
                source.copy(isSelected = if (source.source.id == id) !source.isSelected else source.isSelected)
            }
        }
    }

    fun toggleSelection(config: SelectionConfig) {
        val pinnedSources = sourcePreferences.pinnedSources.get().mapNotNull { it.toLongOrNull() }
        val disabledSources = sourcePreferences.disabledSources.get().mapNotNull { it.toLongOrNull() }
        val isSelected: (Long) -> Boolean = {
            when (config) {
                SelectionConfig.All -> true
                SelectionConfig.None -> false
                SelectionConfig.Pinned -> it in pinnedSources
                SelectionConfig.Enabled -> it !in disabledSources
            }
        }
        updateSources { sources ->
            sources.map { source ->
                source.copy(isSelected = isSelected(source.source.id))
            }
        }
    }

    fun orderSource(from: Int, to: Int) {
        updateSources {
            it.toMutableList()
                .apply {
                    add(to, removeAt(from))
                }
                .toList()
        }
    }

    fun saveSources() {
        state.value.sources
            .filter { source -> source.isSelected }
            .map { source -> source.source.id }
            .let { sources -> sourcePreferences.migrationSources.set(sources) }
    }

    data class State(
        val isLoading: Boolean = true,
        val sources: List<MigrationSource> = emptyList(),
    )

    enum class SelectionConfig {
        All,
        None,
        Pinned,
        Enabled,
    }
}

data class MigrationSource(
    val source: Source,
    val isSelected: Boolean,
) {
    val id: Long
        inline get() = source.id

    val name: String
        inline get() = source.name

    val shortLanguage: String = LocaleHelper.getShortDisplayName(source.lang)
}
