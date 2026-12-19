package mihon.feature.sync

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.BuildConfig
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import mihon.sync.auth.GlcPairingResult
import mihon.sync.auth.PkceHelper
import mihon.sync.engine.SyncCoordinator
import mihon.i18n.fork.R as ForkR

object GlcSyncAuthLauncher {

    fun startSignIn(
        context: Context,
        coordinator: SyncCoordinator,
        useActiveSession: Boolean = false,
    ) {
        // Default to prompt=login so multi-session browser tabs always let the user confirm/pick their GLC ID.
        val prompt = if (useActiveSession) null else PkceHelper.PROMPT_LOGIN
        launchOidc(context, coordinator, prompt = prompt)
    }

    fun startSignUp(context: Context, coordinator: SyncCoordinator) {
        launchOidc(context, coordinator, prompt = PkceHelper.PROMPT_CREATE)
    }

    private fun launchOidc(context: Context, coordinator: SyncCoordinator, prompt: String?) {
        coordinator.beginGlcOidcSignIn(prompt = prompt)
            .onSuccess { authUrl -> openAuthUrl(context, authUrl) }
            .onFailure {
                Toast.makeText(
                    context,
                    ForkR.string.sync_error_client_id_missing,
                    Toast.LENGTH_LONG,
                ).show()
            }
    }

    fun openAuthUrl(context: Context, url: String) {
        val uri = Uri.parse(url)
        val hasCustomTabs = runCatching {
            CustomTabsClient.getPackageName(context, null) != null
        }.getOrDefault(false)
        val launched = if (hasCustomTabs) {
            runCatching {
                CustomTabsIntent.Builder().build().launchUrl(context, uri)
            }.isSuccess
        } else {
            false
        }
        if (!launched) {
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }.onFailure { e ->
                Toast.makeText(
                    context,
                    context.getString(ForkR.string.sync_error_prefix, e.message ?: "No browser available"),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }
}

/**
 * Global host for the GLC multi-mailbox selection dialog so signing in from
 * Onboarding, the More tab, or Cloud Sync Settings always completes cleanly.
 */
@Composable
fun GlobalGlcMailboxPickerHost() {
    val context = LocalContext.current
    val coordinator = remember(context) { context.appGraph.syncCoordinator }
    val pendingMailboxes by coordinator.pendingMailboxSelection.collectAsState()
    val scope = rememberCoroutineScope()

    pendingMailboxes?.let { pending ->
        val ordered = remember(pending.mailboxes) {
            MoreSyncCardFormatter.orderMailboxesForPicker(pending.mailboxes)
        }
        AlertDialog(
            onDismissRequest = { coordinator.dismissMailboxSelection() },
            title = { Text(stringResource(ForkR.string.sync_choose_mailbox)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ordered.forEach { option ->
                        OutlinedButton(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                scope.launch {
                                    val res = coordinator.completeMailboxSelection(
                                        mailboxAddress = option.address,
                                        appVersion = BuildConfig.VERSION_NAME,
                                    )
                                    when (res) {
                                        is GlcPairingResult.Connected -> {
                                            Toast.makeText(
                                                context,
                                                context.getString(ForkR.string.sync_connected_as_toast, res.username),
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                        is GlcPairingResult.Error -> {
                                            Toast.makeText(
                                                context,
                                                context.getString(ForkR.string.sync_error_prefix, res.message),
                                                Toast.LENGTH_LONG,
                                            ).show()
                                        }
                                        is GlcPairingResult.SelectMailbox -> Unit
                                    }
                                }
                            },
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = if (!option.tenant.isNullOrBlank()) {
                                        "${option.address} (${option.tenant})"
                                    } else {
                                        option.address
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (option.isPrimary) {
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                    ) {
                                        Text(
                                            text = stringResource(ForkR.string.sync_mailbox_primary_badge),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { coordinator.dismissMailboxSelection() }) {
                    Text(stringResource(ForkR.string.sync_cancel))
                }
            },
        )
    }
}
