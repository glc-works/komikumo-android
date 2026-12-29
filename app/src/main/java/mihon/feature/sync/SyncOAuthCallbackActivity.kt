package mihon.feature.sync

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.util.view.setComposeContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.app.di.appGraph
import mihon.sync.auth.GlcPairingResult
import mihon.sync.engine.SyncCoordinator
import mihon.telemetry.TelemetryConfig
import tachiyomi.core.common.util.system.logcat
import tachiyomi.presentation.core.screens.LoadingScreen
import java.util.concurrent.atomic.AtomicBoolean
import mihon.i18n.fork.R as ForkR

class SyncOAuthCallbackActivity : BaseActivity() {

    @Inject
    lateinit var syncCoordinator: SyncCoordinator

    private val handling = AtomicBoolean(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appGraph.inject(this)

        setComposeContent {
            LoadingScreen()
        }

        handleIntentUri(intent?.data)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntentUri(intent.data)
    }

    private fun handleIntentUri(uri: Uri?) {
        if (uri == null) {
            returnToApp()
            return
        }
        if (!handling.compareAndSet(false, true)) return

        val code = uri.getQueryParameter("code")
        val state = uri.getQueryParameter("state")
        val error = listOfNotNull(
            uri.getQueryParameter("error")?.takeIf { it.isNotBlank() },
            uri.getQueryParameter("error_description")?.takeIf { it.isNotBlank() },
        ).joinToString(": ").ifBlank { null }

        lifecycleScope.launch {
            try {
                val result = try {
                    syncCoordinator.completeGlcOidcCallback(
                        code = code,
                        state = state,
                        error = error,
                        appVersion = BuildConfig.VERSION_NAME,
                    )
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e) { "OAuth callback failed" }
                    TelemetryConfig.recordException(e)
                    GlcPairingResult.Error(e.message ?: "Unexpected login error")
                }

                withContext(Dispatchers.Main) {
                    when (result) {
                        is GlcPairingResult.Connected -> {
                            val msg = if (result.username.isNotBlank()) {
                                getString(ForkR.string.sync_connected_as_toast, result.username)
                            } else {
                                getString(ForkR.string.sync_connected_toast)
                            }
                            Toast.makeText(
                                this@SyncOAuthCallbackActivity,
                                msg,
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                        is GlcPairingResult.Error -> {
                            Toast.makeText(
                                this@SyncOAuthCallbackActivity,
                                getString(ForkR.string.sync_error_prefix, result.message),
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                        is GlcPairingResult.SelectMailbox -> {
                            // GlobalGlcMailboxPickerHost observes pendingMailboxSelection and displays the picker dialog.
                        }
                    }
                    returnToApp()
                }
            } finally {
                handling.set(false)
            }
        }
    }

    // Finishing first stops CLEAR_TOP from finishing this activity a second time. A launch from a finishing
    // activity is forced into NEW_TASK anyway; setting it explicitly skips the warning, and the shared affinity
    // still resolves to MainActivity's task, so CLEAR_TOP also removes the Custom Tab.
    private fun returnToApp() {
        if (!isFinishing) {
            finish()
        }
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        startActivity(intent)
    }
}
