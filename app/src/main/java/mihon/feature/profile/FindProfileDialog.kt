package mihon.feature.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.launch
import mihon.sync.engine.PrivateProfileInfo
import mihon.i18n.fork.R as ForkR

/** Finds private profiles from the user's other devices by passphrase, then adds one with a PIN for this device. */
@Composable
fun FindProfileDialog(
    isSyncConnected: Boolean,
    onDismiss: () -> Unit,
    onFind: suspend (passphrase: String) -> Result<List<PrivateProfileInfo>>,
    onAdd: suspend (info: PrivateProfileInfo, passphrase: String, pin: String) -> Result<ProfileConfig>,
    onAdded: (ProfileConfig) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var passphrase by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var found by remember { mutableStateOf(emptyList<PrivateProfileInfo>()) }
    var selected by remember { mutableStateOf<PrivateProfileInfo?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    val notConnectedText = stringResource(ForkR.string.profile_find_not_connected)
    val noneFoundText = stringResource(ForkR.string.profile_find_none)
    var errorMessage by remember { mutableStateOf(notConnectedText.takeUnless { isSyncConnected }) }

    // Vaults lock when the app is left, so their names must not stay on screen either.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (found.isNotEmpty() && !isBusy) onDismiss()
    }

    fun launchBusy(block: suspend () -> Unit) {
        isBusy = true
        errorMessage = null
        scope.launch {
            try {
                block()
            } finally {
                isBusy = false
            }
        }
    }

    fun find() = launchBusy {
        onFind(passphrase)
            .onSuccess {
                found = it
                selected = it.firstOrNull()
                if (it.isEmpty()) errorMessage = noneFoundText
            }
            .onFailure { errorMessage = it.message ?: it::class.simpleName }
    }

    fun add(info: PrivateProfileInfo) = launchBusy {
        onAdd(info, passphrase, pin)
            .onSuccess(onAdded)
            .onFailure { errorMessage = it.message ?: it::class.simpleName }
    }

    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = { Text(stringResource(ForkR.string.profile_find_action)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(ForkR.string.profile_find_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = {
                        passphrase = it
                        found = emptyList()
                        selected = null
                        errorMessage = null
                    },
                    label = { Text(stringResource(ForkR.string.profile_find_passphrase)) },
                    singleLine = true,
                    enabled = !isBusy && isSyncConnected,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                found.forEach { info ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !isBusy) { selected = info },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = selected == info,
                            onClick = { selected = info },
                            enabled = !isBusy,
                        )
                        Text(info.displayName, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (selected != null) {
                    OutlinedTextField(
                        value = pin,
                        onValueChange = { input ->
                            if (input.length <= MAX_PROFILE_PIN_LENGTH && input.all(Char::isDigit)) pin = input
                        },
                        label = { Text(stringResource(ForkR.string.profile_find_pin)) },
                        singleLine = true,
                        enabled = !isBusy,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                errorMessage?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (isBusy) CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        },
        confirmButton = {
            val info = selected
            if (info == null) {
                Button(onClick = ::find, enabled = !isBusy && isSyncConnected && passphrase.isNotBlank()) {
                    Text(stringResource(ForkR.string.profile_find_search))
                }
            } else {
                Button(
                    onClick = { add(info) },
                    enabled = !isBusy && pin.length >= MIN_PROFILE_PIN_LENGTH,
                ) {
                    Text(stringResource(ForkR.string.profile_find_add))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isBusy) {
                Text(stringResource(ForkR.string.sync_cancel))
            }
        },
    )
}
