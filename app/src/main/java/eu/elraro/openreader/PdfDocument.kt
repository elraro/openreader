package eu.elraro.openreader

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.system.Os
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * An open PDF, drawn by the platform's PdfRenderer. The renderer allows one open page at a time and isn't thread-safe,
 * so every access is synchronized. The file may be deleted once this is constructed: the descriptors keep it alive.
 */
class PdfDocument(file: File) : Closeable {
    private val source: ParcelFileDescriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer: PdfRenderer
    private var closed = false

    /** Page sizes in points, with the page's own rotation applied. */
    val sizes: List<Pair<Int, Int>>

    init {
        var opened: PdfRenderer? = null
        try {
            val pfd = source.dup()
            opened = try {
                PdfRenderer(pfd) // owns the descriptor from here on
            } catch (e: Exception) {
                try { pfd.close() } catch (_: IOException) {}
                throw e
            }
            val read = (0 until opened.pageCount).map { i ->
                try {
                    opened.openPage(i).use { maxOf(it.width, 1) to maxOf(it.height, 1) }
                } catch (_: Exception) {
                    null // a damaged page stays blank, the others can still be read
                }
            }
            if (read.all { it == null }) throw IOException("no readable pages")
            sizes = read.map { it ?: A4 }
            renderer = opened
        } catch (e: Throwable) {
            opened?.close()
            source.close()
            throw e
        }
    }

    /** Draws page [index] into [clip] of [bitmap]; [matrix] maps page points to bitmap pixels. False once closed. */
    @Synchronized
    fun render(index: Int, bitmap: Bitmap, clip: Rect, matrix: Matrix): Boolean {
        if (closed) return false
        renderer.openPage(index).use { it.render(bitmap, clip, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
        return true
    }

    /** A second descriptor of the original file, for printing. The caller closes it. */
    @Synchronized
    fun dupSource(): ParcelFileDescriptor = source.dup()

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        renderer.close()
        source.close()
    }

    companion object {
        private val A4 = 595 to 842

        /** Readers accept a PDF header anywhere in the first 1024 bytes, as some files start with stray data. */
        const val HEADER_BYTES = 1024

        fun hasMagic(head: ByteArray): Boolean = String(head, Charsets.ISO_8859_1).take(HEADER_BYTES).contains("%PDF-")

        /** Copies the file with positioned reads, so the offset shared with the renderer's descriptor never moves. */
        fun copy(from: ParcelFileDescriptor, to: OutputStream, cancelled: () -> Boolean) {
            val buf = ByteArray(64 * 1024)
            var pos = 0L
            while (!cancelled()) {
                val n = Os.pread(from.fileDescriptor, buf, 0, buf.size, pos)
                if (n <= 0) return
                to.write(buf, 0, n)
                pos += n
            }
        }
    }
}
