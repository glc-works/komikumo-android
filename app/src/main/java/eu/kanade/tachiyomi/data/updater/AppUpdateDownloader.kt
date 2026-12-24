package eu.kanade.tachiyomi.data.updater

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.extension.util.ExtensionInstaller
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.notify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import mihon.telemetry.TelemetryConfig
import okhttp3.CacheControl
import okhttp3.Protocol
import okhttp3.Request
import tachiyomi.core.common.util.system.logcat
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import mihon.i18n.fork.R as ForkR

enum class AppUpdateErrorKind {
    INTERRUPTED_EOF,
    NO_INTERNET,
    TIMEOUT,
    GENERIC,
}

object AppUpdateResumePolicy {
    const val MAX_ATTEMPTS = 3

    fun rangeHeaderFor(existingBytes: Long): String? =
        if (existingBytes > 0L) "bytes=$existingBytes-" else null

    fun resolveTotalBytes(httpCode: Int, existingBytes: Long, contentLength: Long): Long {
        if (contentLength <= 0L) return -1L
        return if (httpCode == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L) {
            existingBytes + contentLength
        } else {
            contentLength
        }
    }

    fun isTruncated(writtenBytes: Long, expectedTotalBytes: Long): Boolean =
        expectedTotalBytes > 0L && writtenBytes < expectedTotalBytes

    fun shouldFallbackToHttp1(error: Throwable): Boolean =
        error is EOFException ||
            error is ProtocolException ||
            error is SocketException ||
            error::class.simpleName.orEmpty().contains("StreamReset", ignoreCase = true)

    fun isTransientNetworkError(error: Throwable): Boolean {
        if (error is CancellationException) return false
        val msg = error.message.orEmpty()
        // Fail fast on permanent client HTTP errors (400, 401, 403, 404, 410, etc.); keep 429 retryable.
        val httpMatch = Regex("""\bHTTP\s+(\d{3})\b""").find(msg)
        if (httpMatch != null) {
            val code = httpMatch.groupValues[1].toIntOrNull()
            if (code != null && code in 400..499 && code != 429) {
                return false
            }
        }
        return error is EOFException ||
            error is SocketTimeoutException ||
            error is InterruptedIOException ||
            error is ProtocolException ||
            error is SocketException ||
            error is IOException
    }

    fun retryDelayMs(attempt: Int): Long = when {
        attempt <= 1 -> 1_500L
        else -> 3_000L
    }

    fun classifyError(error: Throwable): AppUpdateErrorKind = when (error) {
        is EOFException,
        is ProtocolException,
        is SocketException,
        -> AppUpdateErrorKind.INTERRUPTED_EOF
        is SocketTimeoutException,
        is InterruptedIOException,
        -> AppUpdateErrorKind.TIMEOUT
        is UnknownHostException,
        is ConnectException,
        -> AppUpdateErrorKind.NO_INTERNET
        else -> {
            val name = error::class.simpleName.orEmpty()
            if (name.contains("StreamReset", ignoreCase = true)) {
                AppUpdateErrorKind.INTERRUPTED_EOF
            } else {
                AppUpdateErrorKind.GENERIC
            }
        }
    }
}

/**
 * Downloads app update APKs in [AppCoroutineScope] so leaving the update screen does not cancel
 * the download, while posting progress and tap-to-install notifications.
 *
 * Resilient against mid-stream CDN drops ([EOFException] / HTTP/2 resets) via automatic retries,
 * HTTP Range resume, HTTP/1.1 fallback, and truncated-body detection.
 */
@Inject
@SingleIn(AppScope::class)
class AppUpdateDownloader(
    private val context: Context,
    private val network: NetworkHelper,
    @AppCoroutineScope private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(DownloadState())
    val state: StateFlow<DownloadState> = _state.asStateFlow()

    private var downloadJob: Job? = null

    @Volatile
    private var downloadGeneration: Long = 0L

    val apkFile: File
        get() = File(context.externalCacheDir ?: context.cacheDir, "update.apk")

    private val partFile: File
        get() = File(context.externalCacheDir ?: context.cacheDir, "update.apk.part")

    private val partUrlMetaFile: File
        get() = File(context.externalCacheDir ?: context.cacheDir, "update.apk.part.url")

    fun startDownload(versionName: String, downloadLink: String) {
        val current = _state.value
        if (downloadJob?.isActive == true && current.downloadLink == downloadLink) return
        if (current.stage == Stage.Downloaded && current.downloadLink == downloadLink && apkFile.exists()) return

        val generation = ++downloadGeneration
        downloadJob?.cancel()
        downloadJob = scope.launch {
            _state.value = DownloadState(
                downloadLink = downloadLink,
                versionName = versionName,
                progress = 0,
                stage = Stage.Downloading,
                errorMessage = null,
            )
            postProgressNotification(versionName, progress = 0, indeterminate = true)

            try {
                withContext(Dispatchers.IO) { downloadApkWithResume(versionName, downloadLink) }
                if (downloadGeneration != generation) return@launch
                _state.update {
                    it.copy(
                        progress = 100,
                        stage = Stage.Downloaded,
                        errorMessage = null,
                    )
                }
                postReadyNotification(versionName)
            } catch (e: CancellationException) {
                // Only clean up if this job wasn't superseded by a newer startDownload() call.
                if (downloadGeneration == generation) {
                    clearPartFiles()
                    context.cancelNotification(Notifications.ID_APP_UPDATER)
                }
                throw e
            } catch (e: Exception) {
                if (downloadGeneration != generation) return@launch
                logcat(LogPriority.ERROR, e) { "App update download failed" }
                TelemetryConfig.recordException(e)
                // Keep partFile for transient drops so manual Retry can resume via Range.
                if (!AppUpdateResumePolicy.isTransientNetworkError(e)) {
                    clearPartFiles()
                }
                val detail = formatFriendlyError(e)
                _state.update {
                    it.copy(
                        stage = Stage.Failed,
                        errorMessage = detail,
                    )
                }
                postFailedNotification(detail)
            }
        }
    }

    fun cancel(downloadLink: String? = null) {
        if (downloadLink != null && _state.value.downloadLink != downloadLink) return
        downloadJob?.cancel()
        downloadJob = null
        clearPartFiles()
        context.cancelNotification(Notifications.ID_APP_UPDATER)
        _state.value = DownloadState()
    }

    fun buildInstallIntent(): Intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(apkFile.getUriCompat(context), ExtensionInstaller.APK_MIME)
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
    }

    fun launchInstaller(): Result<Unit> = runCatching {
        context.cancelNotification(Notifications.ID_APP_UPDATER)
        context.startActivity(buildInstallIntent())
    }.onFailure { e ->
        logcat(LogPriority.ERROR, e) { "Failed to launch APK installer" }
        TelemetryConfig.recordException(e)
        val detail = e.message?.takeIf { it.isNotBlank() } ?: e::class.simpleName ?: "Install failed"
        _state.update { it.copy(stage = Stage.Failed, errorMessage = detail) }
    }

    private suspend fun downloadApkWithResume(versionName: String, downloadLink: String) {
        val temp = partFile
        val recordedUrl = runCatching { partUrlMetaFile.takeIf { it.exists() }?.readText() }.getOrNull()
        if (recordedUrl != downloadLink) {
            clearPartFiles()
            runCatching { partUrlMetaFile.writeText(downloadLink) }
        }

        var useHttp1Fallback = false
        var lastError: Exception? = null

        for (attempt in 1..AppUpdateResumePolicy.MAX_ATTEMPTS) {
            coroutineContext.ensureActive()
            try {
                downloadAttempt(
                    versionName = versionName,
                    downloadLink = downloadLink,
                    temp = temp,
                    useHttp1Only = useHttp1Fallback,
                )
                val target = apkFile
                target.delete()
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
                partUrlMetaFile.delete()
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                val canRetry = attempt < AppUpdateResumePolicy.MAX_ATTEMPTS &&
                    AppUpdateResumePolicy.isTransientNetworkError(e)
                if (!canRetry) throw e

                if (AppUpdateResumePolicy.shouldFallbackToHttp1(e)) {
                    useHttp1Fallback = true
                }
                logcat(LogPriority.WARN, e) {
                    "App update download interrupted (attempt $attempt/${AppUpdateResumePolicy.MAX_ATTEMPTS}); resuming"
                }
                postProgressNotification(
                    versionName = versionName,
                    progress = _state.value.progress,
                    indeterminate = _state.value.progress <= 0,
                    customText = context.getString(
                        ForkR.string.update_notif_retrying_text,
                        attempt + 1,
                        AppUpdateResumePolicy.MAX_ATTEMPTS,
                    ),
                )
                delay(AppUpdateResumePolicy.retryDelayMs(attempt))
            }
        }

        throw lastError ?: EOFException("App update download failed")
    }

    private suspend fun downloadAttempt(
        versionName: String,
        downloadLink: String,
        temp: File,
        useHttp1Only: Boolean,
    ) {
        val existingBytes = if (temp.exists()) temp.length() else 0L
        val clientBuilder = network.client.newBuilder()
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
        if (useHttp1Only) {
            clientBuilder.protocols(listOf(Protocol.HTTP_1_1))
        }
        val downloadClient = clientBuilder.build()

        val requestBuilder = Request.Builder()
            .url(downloadLink)
            .cacheControl(CacheControl.FORCE_NETWORK)
        val rangeHeader = AppUpdateResumePolicy.rangeHeaderFor(existingBytes)
        if (rangeHeader != null) {
            requestBuilder.header("Range", rangeHeader)
        }
        if (useHttp1Only) {
            requestBuilder.header("Connection", "close")
        }

        downloadClient.newCall(requestBuilder.build()).await().use { response ->
            // HTTP 416 means our partial file is invalid/stale; clear it and retry fresh.
            if (response.code == 416) {
                temp.delete()
                throw EOFException("Range not satisfiable; restarting download")
            }
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code}")
            }

            val isPartial = response.code == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L
            if (!isPartial && existingBytes > 0L) {
                temp.delete()
            }
            val startOffset = if (isPartial) existingBytes else 0L
            val contentLength = response.body.contentLength()
            val expectedTotalBytes = AppUpdateResumePolicy.resolveTotalBytes(
                httpCode = response.code,
                existingBytes = existingBytes,
                contentLength = contentLength,
            )

            var bytesWritten = startOffset
            var savedProgress = _state.value.progress - 1
            var lastUiTick = 0L
            var lastNotifTick = 0L

            response.body.byteStream().use { input ->
                FileOutputStream(temp, isPartial).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        bytesWritten += read

                        if (expectedTotalBytes > 0L) {
                            val progress = ((bytesWritten * 100L) / expectedTotalBytes)
                                .toInt()
                                .coerceIn(0, 100)
                            val now = System.currentTimeMillis()
                            if (progress > savedProgress && now - 200L > lastUiTick) {
                                savedProgress = progress
                                lastUiTick = now
                                _state.update { it.copy(progress = progress) }
                                if (now - 600L > lastNotifTick || progress == 100) {
                                    lastNotifTick = now
                                    postProgressNotification(
                                        versionName = versionName,
                                        progress = progress,
                                        indeterminate = false,
                                    )
                                }
                            }
                        }
                    }
                    output.flush()
                }
            }

            if (AppUpdateResumePolicy.isTruncated(bytesWritten, expectedTotalBytes)) {
                throw EOFException("Incomplete APK download ($bytesWritten / $expectedTotalBytes bytes)")
            }
        }
    }

    private fun clearPartFiles() {
        partFile.delete()
        partUrlMetaFile.delete()
    }

    private fun formatFriendlyError(error: Throwable): String {
        return when (AppUpdateResumePolicy.classifyError(error)) {
            AppUpdateErrorKind.INTERRUPTED_EOF ->
                context.getString(ForkR.string.update_error_interrupted)
            AppUpdateErrorKind.NO_INTERNET ->
                context.getString(ForkR.string.update_error_no_internet)
            AppUpdateErrorKind.TIMEOUT ->
                context.getString(ForkR.string.update_error_timeout)
            AppUpdateErrorKind.GENERIC ->
                error.message?.takeIf { it.isNotBlank() } ?: error::class.simpleName ?: "Download failed"
        }
    }

    private fun postProgressNotification(
        versionName: String,
        progress: Int,
        indeterminate: Boolean,
        customText: String? = null,
    ) {
        context.notify(Notifications.ID_APP_UPDATER, Notifications.CHANNEL_COMMON) {
            setSmallIcon(android.R.drawable.stat_sys_download)
            setContentTitle(context.getString(ForkR.string.update_notif_downloading_title, versionName))
            setContentText(customText ?: context.getString(ForkR.string.update_notif_downloading_text))
            setProgress(100, progress, indeterminate)
            setOngoing(true)
            setOnlyAlertOnce(true)
            setSilent(true)
        }
    }

    private fun postReadyNotification(versionName: String) {
        val installPendingIntent = runCatching {
            PendingIntent.getActivity(
                context,
                Notifications.ID_APP_UPDATER,
                buildInstallIntent(),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }.getOrNull()

        context.notify(Notifications.ID_APP_UPDATER, Notifications.CHANNEL_COMMON) {
            setSmallIcon(R.drawable.ic_mihon)
            setContentTitle(context.getString(ForkR.string.update_notif_ready_title, versionName))
            setContentText(context.getString(ForkR.string.update_notif_ready_text))
            setOngoing(false)
            setAutoCancel(true)
            if (installPendingIntent != null) {
                setContentIntent(installPendingIntent)
            }
        }
    }

    private fun postFailedNotification(reason: String) {
        context.notify(Notifications.ID_APP_UPDATER, Notifications.CHANNEL_COMMON) {
            setSmallIcon(R.drawable.ic_mihon)
            setContentTitle(context.getString(ForkR.string.update_notif_failed_title))
            setContentText(reason)
            setOngoing(false)
            setAutoCancel(true)
        }
    }

    data class DownloadState(
        val downloadLink: String? = null,
        val versionName: String? = null,
        val progress: Int = 0,
        val stage: Stage = Stage.Idle,
        val errorMessage: String? = null,
    )

    enum class Stage {
        Idle,
        Downloading,
        Downloaded,
        Failed,
    }
}
