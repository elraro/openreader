package eu.elraro.openreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfTest {
    private val layout = PdfLayout(listOf(100 to 200, 200 to 100, 100 to 100), width = 1000, gap = 10.0)

    @Test fun recognisesHeaderNearTheStart() {
        assertTrue(PdfDocument.hasMagic("%PDF-1.7\n".toByteArray()))
        assertTrue(PdfDocument.hasMagic(("x".repeat(500) + "%PDF-1.4").toByteArray()))
        assertFalse(PdfDocument.hasMagic(("x".repeat(2000) + "%PDF-1.4").toByteArray()))
        assertFalse(PdfDocument.hasMagic("PK\u0003\u0004".toByteArray()))
        assertFalse(PdfDocument.hasMagic(ByteArray(0)))
    }

    @Test fun stacksPagesAtViewWidth() {
        assertEquals(listOf(2000.0, 500.0, 1000.0), layout.heights.toList())
        assertEquals(listOf(0.0, 2010.0, 2520.0), layout.tops.toList())
        assertEquals(3520.0, layout.height, 0.0)
    }

    @Test fun findsPages() {
        assertEquals(0, layout.pageAt(-50.0))
        assertEquals(0, layout.pageAt(2005.0))
        assertEquals(1, layout.pageAt(2010.0))
        assertEquals(2, layout.pageAt(99999.0))
    }

    @Test fun positionSurvivesAWidthChange() {
        val rotated = PdfLayout(listOf(100 to 200, 200 to 100, 100 to 100), width = 2000, gap = 10.0)
        val pos = layout.positionAt(2260.0)
        assertEquals(1.5, pos, 1e-9)
        assertEquals(rotated.tops[1] + 500, rotated.offsetOf(pos), 1e-6)
    }

    @Test fun zoomKeepsTheFocusedPointAndClamps() {
        val off = PdfLayout.zoomed(300.0, 200.0, 2.0)
        assertEquals((300.0 + 200.0) * 2, off + 200.0, 1e-9)
        assertEquals(0.0, PdfLayout.clamp(-5.0, 1000.0, 400.0), 0.0)
        assertEquals(600.0, PdfLayout.clamp(900.0, 1000.0, 400.0), 0.0)
        assertEquals(-100.0, PdfLayout.clamp(50.0, 200.0, 400.0), 0.0)
    }
}
