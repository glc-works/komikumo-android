package eu.kanade.tachiyomi.ui.browse.source

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.browse.ExtensionScreen
import eu.kanade.presentation.browse.PrivateExtensionUninstallDialog
import eu.kanade.presentation.browse.SourceOptionsDialog
import eu.kanade.presentation.browse.SourceUiModel
import eu.kanade.presentation.browse.SourcesScreen
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.TabContent
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionsViewModel
import eu.kanade.tachiyomi.util.system.isPackageInstalled
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import mihon.core.navigation.BrowseSourceRoute
import mihon.core.navigation.ExtensionDetailsRoute
import mihon.core.navigation.ExtensionFilterRoute
import mihon.core.navigation.ExtensionStoresRoute
import mihon.core.navigation.GlobalSearchRoute
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.SourcesFilterRoute
import mihon.core.navigation.WebViewRoute
import mihon.feature.extension.InstallMissingExtensionsBanner
import mihon.feature.extension.InstallMissingExtensionsSheet
import mihon.feature.extension.InstallMissingExtensionsViewModel
import mihon.feature.search.SourceGroupManagerDialog
import mihon.feature.search.SourcePickerEntry
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.FilterList
import mihon.icons.materialsymbols.rounded.TravelExplore
import tachiyomi.domain.source.model.Pin
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import androidx.compose.ui.res.stringResource as androidStringResource
import mihon.i18n.fork.R as ForkR

enum class SourcesTabSegment {
    ACTIVE,
    EXTENSIONS,
}

@Composable
fun unifiedSourcesTab(
    extensionsViewModel: ExtensionsViewModel,
    activeSegment: SourcesTabSegment,
    onSelectSegment: (SourcesTabSegment) -> Unit,
): TabContent {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val viewModel = metroViewModel<SourcesViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val updatesCount by extensionsViewModel.updatesCount.collectAsStateWithLifecycle()

    val sourceGroupStore = remember { context.appGraph.sourceGroupStore }
    val sourceGroups by sourceGroupStore.groups.collectAsStateWithLifecycle()
    val sourceManager = remember { context.appGraph.sourceManager }

    val installMissingViewModel = if (BuildConfig.ALLOW_APK_EXTENSIONS) {
        metroViewModel<InstallMissingExtensionsViewModel>()
    } else {
        null
    }

    var showGroupManager by remember { mutableStateOf(false) }
    var privateExtensionToUninstall by remember { mutableStateOf<Extension.Installed?>(null) }

    val actions = if (activeSegment == SourcesTabSegment.ACTIVE) {
        listOf(
            AppBar.Action(
                title = stringResource(MR.strings.action_global_search),
                icon = MaterialSymbols.Rounded.TravelExplore,
                onClick = { navigator.push(GlobalSearchRoute()) },
            ),
            AppBar.Action(
                title = stringResource(MR.strings.action_filter),
                icon = MaterialSymbols.Rounded.FilterList,
                onClick = { navigator.push(SourcesFilterRoute) },
            ),
            AppBar.OverflowAction(
                title = androidStringResource(ForkR.string.source_group_manager_title),
                onClick = { showGroupManager = true },
            ),
            AppBar.OverflowAction(
                title = stringResource(MR.strings.extensionStores),
                onClick = { navigator.push(ExtensionStoresRoute) },
            ),
        )
    } else {
        listOfNotNull(
            installMissingViewModel?.let {
                AppBar.OverflowAction(
                    title = androidStringResource(ForkR.string.install_missing_action),
                    onClick = it::start,
                )
            },
            AppBar.OverflowAction(
                title = stringResource(MR.strings.action_filter),
                onClick = { navigator.push(ExtensionFilterRoute) },
            ),
            AppBar.OverflowAction(
                title = stringResource(MR.strings.extensionStores),
                onClick = { navigator.push(ExtensionStoresRoute) },
            ),
        )
    }

    return TabContent(
        titleRes = MR.strings.label_sources,
        badgeNumber = updatesCount.takeIf { it > 0 },
        searchEnabled = activeSegment == SourcesTabSegment.EXTENSIONS,
        actions = actions,
        content = { contentPadding, snackbarHostState ->
            val innerPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding())

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = contentPadding.calculateTopPadding()),
            ) {
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    SegmentedButton(
                        selected = activeSegment == SourcesTabSegment.ACTIVE,
                        onClick = { onSelectSegment(SourcesTabSegment.ACTIVE) },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    ) {
                        Text(
                            text = androidStringResource(ForkR.string.sources_segment_active),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    SegmentedButton(
                        selected = activeSegment == SourcesTabSegment.EXTENSIONS,
                        onClick = { onSelectSegment(SourcesTabSegment.EXTENSIONS) },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    ) {
                        val extLabel = if (updatesCount > 0) {
                            androidStringResource(ForkR.string.sources_segment_install_updates_count, updatesCount)
                        } else {
                            androidStringResource(ForkR.string.sources_segment_install_updates)
                        }
                        Text(
                            text = extLabel,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (activeSegment == SourcesTabSegment.ACTIVE) {
                    val portableSourceIds by androidx.compose.runtime.produceState(
                        initialValue = emptySet<Long>(),
                        key1 = state.items,
                    ) {
                        value = state.items.mapNotNull { model ->
                            val item = model as? SourceUiModel.Item ?: return@mapNotNull null
                            val runtime = sourceManager.get(item.source.id)
                            if (
                                runtime is mihon.feature.portable.PortableHttpSource ||
                                runtime is mihon.feature.portable.AidokuHttpSource
                            ) {
                                item.source.id
                            } else {
                                null
                            }
                        }.toSet()
                    }

                    SourcesScreen(
                        state = state,
                        contentPadding = innerPadding,
                        onClickItem = { source, listing ->
                            navigator.push(BrowseSourceRoute(source.id, listing.query))
                        },
                        onClickPin = viewModel::togglePin,
                        onLongClickItem = viewModel::showSourceDialog,
                        sourceGroups = sourceGroups,
                        portableSourceIds = portableSourceIds,
                        onManageGroups = { showGroupManager = true },
                        onOpenExtensions = { onSelectSegment(SourcesTabSegment.EXTENSIONS) },
                    )
                } else {
                    val extState by extensionsViewModel.state.collectAsStateWithLifecycle()
                    val missingCount = installMissingViewModel
                        ?.missingCount
                        ?.collectAsStateWithLifecycle()
                        ?.value
                        ?: 0

                    BackHandler(enabled = extState.searchQuery != null) {
                        extensionsViewModel.search(null)
                    }

                    if (missingCount > 0 && extState.searchQuery.isNullOrEmpty()) {
                        InstallMissingExtensionsBanner(
                            count = missingCount,
                            onInstall = { installMissingViewModel?.start() },
                        )
                    }

                    ExtensionScreen(
                        state = extState,
                        contentPadding = innerPadding,
                        searchQuery = extState.searchQuery,
                        onLongClickItem = { extension ->
                            when (extension) {
                                is Extension.Available -> extensionsViewModel.installExtension(extension)
                                is Extension.Installed -> {
                                    if (context.isPackageInstalled(extension.pkgName)) {
                                        extensionsViewModel.uninstallExtension(extension)
                                    } else {
                                        privateExtensionToUninstall = extension
                                    }
                                }
                            }
                        },
                        onClickItemCancel = extensionsViewModel::cancelInstallUpdateExtension,
                        onClickUpdateAll = extensionsViewModel::updateAllExtensions,
                        onOpenWebView = { extension ->
                            extension.sources.getOrNull(0)?.let {
                                navigator.push(
                                    WebViewRoute(
                                        url = it.baseUrl,
                                        initialTitle = it.name,
                                        sourceId = it.id,
                                    ),
                                )
                            }
                        },
                        onInstallExtension = extensionsViewModel::installExtension,
                        onOpenExtension = {
                            if (mihon.feature.portable.PortableExtensionAdapter.isPortablePkg(it.pkgName)) {
                                val configurable = it.sources.firstOrNull { src ->
                                    src is eu.kanade.tachiyomi.source.ConfigurableSource
                                }
                                if (configurable != null) {
                                    navigator.push(mihon.core.navigation.SourcePreferencesRoute(configurable.id))
                                } else {
                                    privateExtensionToUninstall = it
                                }
                            } else {
                                navigator.push(ExtensionDetailsRoute(it.pkgName))
                            }
                        },
                        onTrustExtension = { extensionsViewModel.trustExtension(it) },
                        onUninstallExtension = { extensionsViewModel.uninstallExtension(it) },
                        onUpdateExtension = extensionsViewModel::updateExtension,
                        onRefresh = extensionsViewModel::findAvailableExtensions,
                    )
                }
            }

            state.dialog?.let { dialog ->
                val source = dialog.source
                SourceOptionsDialog(
                    source = source,
                    onClickPin = {
                        viewModel.togglePin(source)
                        viewModel.closeDialog()
                    },
                    onClickDisable = {
                        viewModel.toggleSource(source)
                        viewModel.closeDialog()
                    },
                    onDismiss = viewModel::closeDialog,
                )
            }

            if (showGroupManager) {
                val pickerEntries = remember(state.items) {
                    state.items
                        .mapNotNull { (it as? SourceUiModel.Item)?.source }
                        .distinctBy { it.id }
                        .map { src ->
                            SourcePickerEntry(
                                id = src.id,
                                name = src.name,
                                lang = src.lang,
                                isPinned = Pin.Pinned in src.pin,
                            )
                        }
                }
                SourceGroupManagerDialog(
                    groups = sourceGroups,
                    sources = pickerEntries,
                    onSaveGroup = { name, ids, existingId ->
                        sourceGroupStore.saveGroup(name, ids, existingId)
                    },
                    onDeleteGroup = { sourceGroupStore.deleteGroup(it) },
                    onDismiss = { showGroupManager = false },
                )
            }

            installMissingViewModel?.let { InstallMissingExtensionsSheet(it) }

            privateExtensionToUninstall?.let { extension ->
                PrivateExtensionUninstallDialog(
                    extension = extension,
                    onConfirm = {
                        extensionsViewModel.uninstallExtension(extension)
                    },
                    onDismissRequest = {
                        privateExtensionToUninstall = null
                    },
                )
            }

            val internalErrString = stringResource(MR.strings.internal_error)
            LaunchedEffect(Unit) {
                viewModel.events.collectLatest { event ->
                    when (event) {
                        SourcesViewModel.Event.FailedFetchingSources -> {
                            launch { snackbarHostState.showSnackbar(internalErrString) }
                        }
                    }
                }
            }
        },
    )
}

@Composable
fun sourcesTab(): TabContent {
    val extensionsViewModel = metroViewModel<ExtensionsViewModel>()
    return unifiedSourcesTab(
        extensionsViewModel = extensionsViewModel,
        activeSegment = SourcesTabSegment.ACTIVE,
        onSelectSegment = {},
    )
}
