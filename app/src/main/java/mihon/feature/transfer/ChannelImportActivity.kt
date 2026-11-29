package mihon.feature.transfer

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.lifecycleScope
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreWorker
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.workManager
import eu.kanade.tachiyomi.util.view.setComposeContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import mihon.i18n.fork.R as ForkR
import tachiyomi.presentation.core.i18n.stringResource as mrStringResource

/** Receives a backup from the sibling channel, which only builds signed with our key may start. */
class ChannelImportActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        registerSecureActivity(this)

        val data = intent.data
        val source = ChannelTransfer.sender(
            action = intent.action,
            scheme = data?.scheme,
            authority = data?.authority,
            flags = intent.flags,
            callingPackage = callingPackage,
            ownPackage = packageName,
        )
        if (data == null || source == null) {
            logcat(LogPriority.WARN) { "Rejected channel import from $callingPackage" }
            toast(getString(ForkR.string.channel_import_rejected))
            finish()
            return
        }
        val sourceSignedIn = intent.getBooleanExtra(ChannelTransfer.EXTRA_SYNC_SIGNED_IN, false)

        // Copied again after a recreation, since an interrupted copy may have left the file incomplete
        var copied by mutableStateOf<Uri?>(null)
        lifecycleScope.launch {
            copied = try {
                withContext(Dispatchers.IO) { copy(data) }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
                toast(getString(ForkR.string.channel_transfer_failed, e.message))
                finish()
                return@launch
            }
        }

        setComposeContent {
            val uri = copied ?: return@setComposeContent
            AlertDialog(
                onDismissRequest = ::finish,
                title = { Text(stringResource(ForkR.string.channel_import_title, stringResource(source.label))) },
                text = {
                    Column(Modifier.padding(top = MaterialTheme.padding.small)) {
                        Text(stringResource(ForkR.string.channel_import_info))
                    }
                },
                confirmButton = {
                    TextButton(onClick = { startImport(uri, sourceSignedIn) }) {
                        Text(stringResource(ForkR.string.channel_import_action))
                    }
                },
                dismissButton = {
                    TextButton(onClick = ::finish) { Text(mrStringResource(MR.strings.action_cancel)) }
                },
            )
        }
    }

    private fun startImport(uri: Uri, sourceSignedIn: Boolean) {
        lifecycleScope.launch {
            // The worker keeps a running restore and would drop this one
            if (BackupRestoreWorker.isRunning(workManager)) {
                toast(MR.strings.restore_in_progress)
                return@launch
            }
            BackupRestoreWorker.start(workManager, uri, RestoreOptions())
            if (sourceSignedIn) {
                toast(getString(ForkR.string.channel_import_sync_hint), Toast.LENGTH_LONG)
            } else {
                toast(getString(ForkR.string.channel_import_started))
            }
            openApp()
        }
    }

    private fun copy(uri: Uri): Uri {
        val file = ChannelTransfer.incomingFile(this)
        contentResolver.openInputStream(uri)!!.use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        return Uri.fromFile(file)
    }

    private fun openApp() {
        finish()
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        )
    }
}
