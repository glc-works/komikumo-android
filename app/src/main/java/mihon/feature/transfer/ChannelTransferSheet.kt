package mihon.feature.transfer

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.components.AdaptiveSheet
import eu.kanade.presentation.components.TabbedDialogPaddings
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.sync.config.SyncPreferences
import mihon.sync.model.SyncBackendType
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.LabeledCheckbox
import tachiyomi.presentation.core.components.material.padding
import mihon.i18n.fork.R as ForkR
import tachiyomi.presentation.core.i18n.stringResource as mrStringResource

@Composable
fun ChannelTransferSheet(target: Channel, onDismissRequest: () -> Unit) {
    val context = LocalContext.current
    val viewModel = metroViewModel<ChannelTransferViewModel>()
    val state by viewModel.state.collectAsState()

    // A result, not a fire-and-forget start: the target reads our calling package to know who sent the backup
    val sendToTarget = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        ChannelTransfer.outgoingFile(context).delete()
        onDismissRequest()
    }

    AdaptiveSheet(onDismissRequest = { if (!state.sending) onDismissRequest() }) {
        Column(
            modifier = Modifier
                .padding(vertical = TabbedDialogPaddings.Vertical, horizontal = TabbedDialogPaddings.Horizontal)
                .verticalScroll(rememberScrollState())
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            Text(
                text = stringResource(ForkR.string.channel_transfer_title, stringResource(target.label)),
                style = MaterialTheme.typography.headlineSmall,
            )
            if (target == Channel.STABLE) {
                Text(
                    text = stringResource(ForkR.string.channel_transfer_to_stable_warning),
                    color = MaterialTheme.colorScheme.error,
                )
            }
            (BackupOptions.libraryOptions + BackupOptions.settingsOptions).forEach { option ->
                LabeledCheckbox(
                    label = mrStringResource(option.label),
                    checked = option.getter(state.options),
                    onCheckedChange = { viewModel.toggle(option.setter, it) },
                    enabled = !state.sending && option.enabled(state.options),
                )
            }
            Text(stringResource(ForkR.string.channel_transfer_extensions_note))
            Text(stringResource(ForkR.string.channel_transfer_sync_note))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (state.sending) CircularProgressIndicator()
                TextButton(onClick = onDismissRequest, enabled = !state.sending) {
                    Text(mrStringResource(MR.strings.action_cancel))
                }
                Button(
                    onClick = {
                        viewModel.send(context, target) { intent ->
                            sendToTarget.launch(intent)
                        }
                    },
                    enabled = !state.sending && state.options.canCreate(),
                ) {
                    Text(stringResource(ForkR.string.channel_transfer_action))
                }
            }
        }
    }
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class ChannelTransferViewModel(
    private val backupCreatorFactory: BackupCreator.Factory,
    private val syncPreferences: SyncPreferences,
) : ViewModel() {

    val state: StateFlow<State>
        field = MutableStateFlow(State())

    fun toggle(setter: (BackupOptions, Boolean) -> BackupOptions, enabled: Boolean) {
        state.update { it.copy(options = setter(it.options, enabled)) }
    }

    fun send(context: Context, target: Channel, launch: (Intent) -> Unit) {
        state.update { it.copy(sending = true) }
        viewModelScope.launch {
            val file = ChannelTransfer.outgoingFile(context)
            try {
                withContext(Dispatchers.IO) {
                    file.createNewFile()
                    backupCreatorFactory.create(isAutoBackup = false).backup(Uri.fromFile(file), state.value.options)
                }
                val intent = Intent(ChannelTransfer.ACTION_IMPORT)
                    .setClassName(target.packageName, ChannelTransfer.IMPORT_ACTIVITY)
                    .setDataAndType(file.getUriCompat(context), "application/octet-stream")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .putExtra(
                        ChannelTransfer.EXTRA_SYNC_SIGNED_IN,
                        syncPreferences.backendType.get() != SyncBackendType.NONE,
                    )
                launch(intent)
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
                file.delete()
                context.toast(context.getString(ForkR.string.channel_transfer_failed, e.message))
            } finally {
                state.update { it.copy(sending = false) }
            }
        }
    }

    data class State(
        val options: BackupOptions = ChannelTransfer.defaultOptions,
        val sending: Boolean = false,
    )
}
