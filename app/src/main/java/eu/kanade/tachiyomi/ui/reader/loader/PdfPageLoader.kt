package eu.kanade.tachiyomi.ui.reader.loader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

/**
 * Loader used to render pages on demand from a local `.pdf` comic/document using Android [PdfRenderer].
 */
internal class PdfPageLoader(
    private val context: Context,
    private val file: UniFile,
) : PageLoader() {

    override var isLocal: Boolean = true

    private val renderLock = Any()
    private var tempFile: File? = null
    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null

    private fun ensureRenderer(): PdfRenderer {
        renderer?.let { return it }
        val directFd = runCatching { context.contentResolver.openFileDescriptor(file.uri, "r") }.getOrNull()
        var createdTemp: File? = null
        val fd = if (directFd != null) {
            directFd
        } else {
            val cached = File.createTempFile("mihon_pdf_", ".pdf", context.cacheDir)
            createdTemp = cached
            try {
                file.openInputStream().use { input ->
                    cached.outputStream().use { output -> input.copyTo(output) }
                }
                ParcelFileDescriptor.open(cached, ParcelFileDescriptor.MODE_READ_ONLY)
            } catch (e: Exception) {
                runCatching { cached.delete() }
                throw e
            }
        }
        return try {
            PdfRenderer(fd).also {
                tempFile = createdTemp
                pfd = fd
                renderer = it
            }
        } catch (e: SecurityException) {
            runCatching { fd.close() }
            runCatching { createdTemp?.delete() }
            throw IllegalStateException("Password-protected PDF files are not supported", e)
        } catch (e: Exception) {
            runCatching { fd.close() }
            runCatching { createdTemp?.delete() }
            throw e
        }
    }

    override suspend fun getPages(): List<ReaderPage> {
        val count = synchronized(renderLock) {
            check(!isRecycled)
            ensureRenderer().pageCount
        }
        return (0 until count).map { index ->
            ReaderPage(index).apply {
                stream = { renderPageAsJpegStream(index) }
                status = Page.State.Ready
            }
        }
    }

    private fun renderPageAsJpegStream(index: Int): InputStream = synchronized(renderLock) {
        check(!isRecycled) { "PdfPageLoader already recycled" }
        val activeRenderer = ensureRenderer()
        activeRenderer.openPage(index).use { page ->
            val (w, h) = computePdfRenderSize(page.width, page.height)
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            try {
                Canvas(bitmap).drawColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                val out = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
                ByteArrayInputStream(out.toByteArray())
            } finally {
                bitmap.recycle()
            }
        }
    }

    override suspend fun loadPage(page: ReaderPage) {
        check(!isRecycled)
    }

    override fun recycle() {
        super.recycle()
        synchronized(renderLock) {
            runCatching { renderer?.close() }
            renderer = null
            runCatching { pfd?.close() }
            pfd = null
            runCatching { tempFile?.delete() }
            tempFile = null
        }
    }

    companion object {
        internal const val DEFAULT_TARGET_MAX_DIM = 2048
        internal const val DEFAULT_SCALE = 2.5f

        /**
         * Scales PDF points (72dpi) up for sharp mobile display while capping the longest edge
         * at [targetMaxDim] to prevent bitmap OOM on oversized pages.
         */
        internal fun computePdfRenderSize(
            pageWidth: Int,
            pageHeight: Int,
            scale: Float = DEFAULT_SCALE,
            targetMaxDim: Int = DEFAULT_TARGET_MAX_DIM,
        ): Pair<Int, Int> {
            val safeW = pageWidth.coerceAtLeast(1)
            val safeH = pageHeight.coerceAtLeast(1)
            val desiredW = safeW * scale
            val desiredH = safeH * scale
            val maxEdge = maxOf(desiredW, desiredH)
            val ratio = if (maxEdge > targetMaxDim) targetMaxDim / maxEdge else 1f
            return Pair(
                (desiredW * ratio).toInt().coerceAtLeast(1),
                (desiredH * ratio).toInt().coerceAtLeast(1),
            )
        }
    }
}
