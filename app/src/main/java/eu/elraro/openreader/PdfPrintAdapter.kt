package eu.elraro.openreader

import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import java.io.FileOutputStream
import kotlin.concurrent.thread

/** Hands the original PDF to the print system, which fits its pages to the chosen paper itself. */
class PdfPrintAdapter(private val source: ParcelFileDescriptor, private val name: String, private val pages: Int) : PrintDocumentAdapter() {
    override fun onLayout(old: PrintAttributes?, new: PrintAttributes, cancel: CancellationSignal, callback: LayoutResultCallback, extras: Bundle?) {
        if (cancel.isCanceled) return callback.onLayoutCancelled()
        val info = PrintDocumentInfo.Builder("$name.pdf").setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(pages).build()
        callback.onLayoutFinished(info, false) // the file is the same whatever the paper
    }

    override fun onWrite(ranges: Array<out PageRange>, dest: ParcelFileDescriptor, cancel: CancellationSignal, callback: WriteResultCallback) {
        val from = try {
            source.dup() // onFinish may close the source while the copy is running
        } catch (e: Exception) {
            return callback.onWriteFailed(e.message)
        }
        thread {
            try {
                from.use { FileOutputStream(dest.fileDescriptor).use { out -> PdfDocument.copy(it, out) { cancel.isCanceled } } }
                if (cancel.isCanceled) callback.onWriteCancelled() else callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            } catch (e: Exception) {
                callback.onWriteFailed(e.message)
            }
        }
    }

    override fun onFinish() = source.close()
}
