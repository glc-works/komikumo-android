package mihon.feature.migration

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import mihon.app.di.appGraph
import mihon.core.navigation.ExtensionStoresRoute
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MigrationConfigRoute
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.ArrowForward
import mihon.icons.materialsymbols.rounded.Add
import mihon.icons.materialsymbols.rounded.Refresh
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.model.StubSource
import tachiyomi.presentation.core.components.material.Scaffold
import mihon.i18n.fork.R as ForkR

@Serializable
data object ApkToPortableMigrationScreen : NavKey {

    @Composable
    fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.current
        val scope = rememberCoroutineScope()
        val graph = remember { context.appGraph }
        val portableManager = graph.portablePluginManager
        val portableState by portableManager.state.collectAsState()

        var isLoading by remember { mutableStateOf(true) }
        var isWorking by remember { mutableStateOf(false) }
        var mangaIdsBySource by remember { mutableStateOf<Map<Long, List<Long>>>(emptyMap()) }
        var librarySources by remember { mutableStateOf<List<Pair<Source, Long>>>(emptyList()) }
        var showAddRepoBox by remember { mutableStateOf(false) }
        var repoUrlInput by remember { mutableStateOf("") }
        var repoError by remember { mutableStateOf<String?>(null) }
        var refreshTick by remember { mutableIntStateOf(0) }

        LaunchedEffect(portableState.activeProfileId, refreshTick) {
            isLoading = librarySources.isEmpty()
            try {
                val (sources, groupedIds) = withContext(Dispatchers.IO) {
                    val profileState = graph.profileManager.state.value
                    val favorites = graph.getFavorites.await()
                    val filtered = favorites.filter { manga ->
                        val catIds = graph.getCategories.await(manga.id)
                            .filterNot { it.isSystemCategory }
                            .map { it.id }
                        profileState.isMangaVisible(catIds)
                    }
                    val bySource = filtered.groupBy { it.source }
                    val sourcePairs = bySource.map { (sourceId, list) ->
                        val src = graph.sourceManager.getOrStub(sourceId)
                        Source(
                            id = src.id,
                            lang = src.lang,
                            name = src.name,
                            supportsLatest = false,
                            isStub = src is StubSource,
                        ) to list.size.toLong()
                    }
                    sourcePairs to bySource.mapValues { (_, list) -> list.map { it.id } }
                }
                librarySources = sources
                mangaIdsBySource = groupedIds
            } finally {
                isLoading = false
            }
        }

        val candidates = remember(librarySources, portableState.installedPlugins, portableState.repos) {
            ApkToPortableMigrationPlanner.buildMigrationPlan(
                librarySources = librarySources,
                installedPlugins = portableState.installedPlugins,
                repos = portableState.repos,
            )
        }
        val matchedCount = remember(candidates) { candidates.count { it.matchedPlugin != null } }
        val installableMatches = remember(candidates) {
            candidates.mapNotNull { cand ->
                val match = cand.matchedPlugin
                if (match != null && !match.isInstalled && match.repoEntry != null) match.repoEntry else null
            }.distinctBy { it.manifest.pluginId }
        }

        fun launchMigration(sourceId: Long, targetSourceId: Long?) {
            val ids = mangaIdsBySource[sourceId].orEmpty()
            if (ids.isEmpty()) return
            if (targetSourceId != null) {
                val current = graph.sourcePreferences.migrationSources.get()
                graph.sourcePreferences.migrationSources.set(
                    ApkToPortableMigrationPlanner.prioritizeTargetSource(current, targetSourceId),
                )
            }
            navigator.push(MigrationConfigRoute(ids))
        }

        val addRepoActionTitle = stringResource(ForkR.string.apk_to_portable_add_repo)
        val refreshTitle = stringResource(ForkR.string.sync_action_now)

        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(ForkR.string.apk_to_portable_title),
                    navigateUp = navigator::pop,
                    actions = {
                        AppBarActions(
                            listOf(
                                AppBar.Action(
                                    title = addRepoActionTitle,
                                    icon = MaterialSymbols.Rounded.Add,
                                    onClick = { showAddRepoBox = !showAddRepoBox },
                                ),
                                AppBar.Action(
                                    title = refreshTitle,
                                    icon = MaterialSymbols.Rounded.Refresh,
                                    onClick = {
                                        scope.launch {
                                            isWorking = true
                                            try {
                                                portableManager.refreshAllRepos()
                                                refreshTick++
                                            } finally {
                                                isWorking = false
                                            }
                                        }
                                    },
                                ),
                            ),
                        )
                    },
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { contentPadding ->
            if (isLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
                return@Scaffold
            }

            LazyColumn(
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = contentPadding.calculateTopPadding() + 8.dp,
                    bottom = contentPadding.calculateBottomPadding() + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (portableState.repos.isEmpty() || showAddRepoBox) {
                    item(key = "add_repo_card") {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = stringResource(ForkR.string.apk_to_portable_no_repo_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = stringResource(ForkR.string.apk_to_portable_no_repo_summary),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                OutlinedTextField(
                                    value = repoUrlInput,
                                    onValueChange = {
                                        repoUrlInput = it
                                        repoError = null
                                    },
                                    singleLine = true,
                                    placeholder = {
                                        Text(stringResource(ForkR.string.apk_to_portable_repo_url_hint))
                                    },
                                    isError = repoError != null,
                                    supportingText = repoError?.let { err -> { Text(err) } },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Button(
                                        enabled = !isWorking && repoUrlInput.isNotBlank(),
                                        onClick = {
                                            scope.launch {
                                                isWorking = true
                                                repoError = null
                                                try {
                                                    val res = portableManager.addAndVerifyRepo(repoUrlInput)
                                                    if (res.isSuccess) {
                                                        val saved = res.getOrThrow()
                                                        repoUrlInput = ""
                                                        showAddRepoBox = false
                                                        Toast.makeText(
                                                            context,
                                                            context.getString(
                                                                ForkR.string.apk_to_portable_repo_added,
                                                                saved.name,
                                                            ),
                                                            Toast.LENGTH_SHORT,
                                                        ).show()
                                                    } else {
                                                        repoError = res.exceptionOrNull()?.message
                                                            ?: "Failed to load repo"
                                                    }
                                                } finally {
                                                    isWorking = false
                                                }
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text(stringResource(ForkR.string.apk_to_portable_add_repo))
                                    }
                                    OutlinedButton(
                                        onClick = { navigator.push(ExtensionStoresRoute) },
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text(
                                            text = stringResource(ForkR.string.apk_to_portable_open_repos),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (candidates.isEmpty()) {
                    item(key = "all_done") {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = stringResource(ForkR.string.apk_to_portable_all_done),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }
                } else {
                    item(key = "summary_card") {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = stringResource(
                                        ForkR.string.apk_to_portable_summary,
                                        matchedCount,
                                        candidates.size,
                                    ),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                if (!portableState.allowNsfw) {
                                    Text(
                                        text = stringResource(ForkR.string.apk_to_portable_nsfw_note),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (installableMatches.isNotEmpty()) {
                                    FilledTonalButton(
                                        enabled = !isWorking,
                                        onClick = {
                                            scope.launch {
                                                isWorking = true
                                                try {
                                                    var ok = 0
                                                    for (entry in installableMatches) {
                                                        if (portableManager.installFromRepoEntry(entry).isSuccess) {
                                                            ok++
                                                        }
                                                    }
                                                    Toast.makeText(
                                                        context,
                                                        context.getString(
                                                            ForkR.string.apk_to_portable_install_all_done,
                                                            ok,
                                                        ),
                                                        Toast.LENGTH_SHORT,
                                                    ).show()
                                                } finally {
                                                    isWorking = false
                                                }
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            stringResource(
                                                ForkR.string.apk_to_portable_install_all,
                                                installableMatches.size,
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    items(items = candidates, key = { it.sourceId }) { candidate ->
                        ApkCandidateCard(
                            candidate = candidate,
                            enabled = !isWorking,
                            onMigrateInstalled = { targetId ->
                                launchMigration(candidate.sourceId, targetId)
                            },
                            onInstallAndMigrate = { match ->
                                val entry = match.repoEntry ?: return@ApkCandidateCard
                                scope.launch {
                                    isWorking = true
                                    try {
                                        val res = portableManager.installFromRepoEntry(entry)
                                        if (res.isSuccess) {
                                            launchMigration(candidate.sourceId, match.targetSourceId)
                                        } else {
                                            Toast.makeText(
                                                context,
                                                res.exceptionOrNull()?.message ?: "Install failed",
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                    } finally {
                                        isWorking = false
                                    }
                                }
                            },
                            onMigrateManual = {
                                launchMigration(candidate.sourceId, null)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ApkCandidateCard(
    candidate: ApkSourceMigrationCandidate,
    enabled: Boolean,
    onMigrateInstalled: (Long) -> Unit,
    onInstallAndMigrate: (MatchedPortablePlugin) -> Unit,
    onMigrateManual: () -> Unit,
) {
    val match = candidate.matchedPlugin
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = candidate.sourceName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = buildString {
                            if (candidate.sourceLang.isNotBlank()) {
                                append(candidate.sourceLang.uppercase())
                                append(" · ")
                            }
                            append(
                                stringResource(
                                    ForkR.string.apk_to_portable_manga_count,
                                    candidate.mangaCount.toInt(),
                                ),
                            )
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                when {
                    match != null && match.isInstalled -> {
                        Button(
                            enabled = enabled,
                            onClick = { onMigrateInstalled(match.targetSourceId) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(
                                imageVector = MaterialSymbols.AutoMirroredRounded.ArrowForward,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = stringResource(
                                    ForkR.string.apk_to_portable_action_migrate,
                                    candidate.mangaCount.toInt(),
                                ),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                    match != null && match.repoEntry != null -> {
                        FilledTonalButton(
                            enabled = enabled,
                            onClick = { onInstallAndMigrate(match) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = stringResource(ForkR.string.apk_to_portable_action_install_migrate),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                    else -> {
                        TextButton(
                            enabled = enabled,
                            onClick = onMigrateManual,
                        ) {
                            Text(
                                text = stringResource(ForkR.string.apk_to_portable_action_manual),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }

            Text(
                text = when {
                    match != null && match.isInstalled -> stringResource(
                        ForkR.string.apk_to_portable_matched_installed,
                        match.name,
                    )
                    match != null -> stringResource(
                        ForkR.string.apk_to_portable_matched_repo,
                        match.name,
                        match.repoName ?: "Non-APK",
                    )
                    else -> stringResource(ForkR.string.apk_to_portable_unmatched)
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (match != null) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
}
