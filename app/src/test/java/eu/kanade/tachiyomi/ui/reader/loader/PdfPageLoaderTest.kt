package eu.kanade.tachiyomi.ui.reader.loader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PdfPageLoaderTest {

    @Test
    fun `computePdfRenderSize upscales standard comic page to crisp resolution`() {
        val (w, h) = PdfPageLoader.computePdfRenderSize(pageWidth = 400, pageHeight = 600)
        assertEquals(1000, w)
        assertEquals(1500, h)
    }

    @Test
    fun `computePdfRenderSize caps tall page at 2048px while preserving aspect ratio`() {
        val (w, h) = PdfPageLoader.computePdfRenderSize(pageWidth = 600, pageHeight = 1200)
        assertEquals(1024, w)
        assertEquals(2048, h)
    }

    @Test
    fun `computePdfRenderSize caps wide double-page spread at 2048px`() {
        val (w, h) = PdfPageLoader.computePdfRenderSize(pageWidth = 1600, pageHeight = 1000)
        assertEquals(2048, w)
        assertEquals(1280, h)
    }

    @Test
    fun `computePdfRenderSize guards zero or negative page dimensions`() {
        val (w, h) = PdfPageLoader.computePdfRenderSize(pageWidth = 0, pageHeight = -10)
        assertEquals(2, w)
        assertEquals(2, h)
    }
}
