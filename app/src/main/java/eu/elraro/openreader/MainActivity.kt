package eu.elraro.openreader

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.print.PrintAttributes
import android.print.PrintManager
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var pdf: PdfView
    private var shownPdf: PdfDocument? = null
    private lateinit var empty: LinearLayout
    private lateinit var spinner: ProgressBar
    private var docTitle = ""
    private var pageSizePt: Pair<Double, Double>? = null
    private var pageLoaded = false
    private val worker = Executors.newSingleThreadExecutor()

    private var currentUri: Uri? = null
    private var appliedSettings = ""

    private fun settingsSignature() = "${Prefs.theme(this)}|${Prefs.language(this)}|${Prefs.darkDocuments(this)}"

    override fun onResume() {
        super.onResume()
        if (appliedSettings.isNotEmpty() && appliedSettings != settingsSignature()) recreate()
    }

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Prefs.wrap(newBase))

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        currentUri?.let { outState.putString("uri", it.toString()) }
        if (shownPdf != null) outState.putDouble("pdfPosition", pdf.position())
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(Prefs.themeRes(this))
        super.onCreate(savedInstanceState)
        appliedSettings = settingsSignature()
        val root = FrameLayout(this)

        web = WebView(this).apply {
            settings.javaScriptEnabled = true // only the pagination script (nonce-protected by the page's CSP) runs
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.layoutAlgorithm = WebSettings.LayoutAlgorithm.NORMAL
            settings.textZoom = 100
            setBackgroundColor(if (Prefs.isDark(this@MainActivity)) 0xFF121212.toInt() else 0xFFFFFFFF.toInt())
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val url = request.url.toString()
                    if (!url.startsWith(Fonts.BASE_URL + "fonts/")) return null
                    return try {
                        val name = url.removePrefix(Fonts.BASE_URL + "fonts/").substringBefore('?')
                        if (!name.matches(Regex("[A-Za-z]+-[A-Za-z]+\\.ttf"))) return null
                        WebResourceResponse("font/ttf", null, assets.open("fonts/$name")).apply {
                            responseHeaders = mapOf("Access-Control-Allow-Origin" to "*")
                        }
                    } catch (e: java.io.IOException) {
                        null
                    }
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val uri = request.url
                    if (uri.host == "appassets.local") return false // in-page anchors (sheet tabs)
                    if (uri.scheme == "http" || uri.scheme == "https" || uri.scheme == "mailto") {
                        try { startActivity(Intent(Intent.ACTION_VIEW, uri)) } catch (_: Exception) {}
                    }
                    return true // never navigate inside the viewer
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    if (shownPdf != null) return // the blank page loaded when a PDF replaces a document
                    pageLoaded = true
                    spinner.visibility = View.GONE
                    invalidateOptionsMenu()
                }
            }
            webChromeClient = object : android.webkit.WebChromeClient() {
                override fun onReceivedTitle(view: WebView, t: String?) {
                    // the pagination script reports how many pages the document came to
                    if (shownPdf == null && t != null && t.startsWith("pages:")) actionBar?.subtitle = getString(R.string.pages_count, t.removePrefix("pages:").toIntOrNull() ?: 0)
                }
            }
            visibility = View.GONE
        }
        root.addView(web, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        pdf = PdfView(this).apply {
            dark = Prefs.isDark(context) && Prefs.darkDocuments(context)
            setBackgroundColor(if (dark) 0xFF303030.toInt() else if (Prefs.isDark(context)) 0xFF121212.toInt() else 0xFFE0E0E0.toInt())
            onPage = { page, count -> actionBar?.subtitle = "$page / $count" }
            visibility = View.GONE
        }
        root.addView(pdf, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        empty = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
            addView(TextView(context).apply {
                text = getString(R.string.empty_hint)
                gravity = Gravity.CENTER
                textSize = 16f
            })
            addView(Button(context).apply {
                text = getString(R.string.open_document)
                setOnClickListener { pickDocument() }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        root.addView(empty, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        spinner = ProgressBar(this).apply { visibility = View.GONE }
        root.addView(spinner, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        setContentView(root)

        val uri = savedInstanceState?.getString("uri")?.let { Uri.parse(it) } ?: incomingUri(intent)
        if (uri != null) openUri(uri, savedInstanceState?.getDouble("pdfPosition") ?: 0.0)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        incomingUri(intent)?.let { openUri(it) }
    }

    private fun incomingUri(i: Intent?): Uri? = when (i?.action) {
        Intent.ACTION_VIEW -> i.data
        else -> null
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, MENU_OPEN, 0, R.string.open_document).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        menu.add(0, MENU_PDF, 1, R.string.export_pdf).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        menu.add(0, MENU_SETTINGS, 2, R.string.settings).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(MENU_PDF)?.isEnabled = pageLoaded
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        MENU_OPEN -> { pickDocument(); true }
        MENU_PDF -> { exportPdf(); true }
        MENU_SETTINGS -> { startActivityForResult(Intent(this, SettingsActivity::class.java), REQ_SETTINGS); true }
        else -> super.onOptionsItemSelected(item)
    }

    private fun pickDocument() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(MIME_PDF, MIME_DOCX, MIME_XLSX, MIME_PPTX, MIME_DOC, MIME_XLS, MIME_PPT))
        }
        startActivityForResult(i, REQ_OPEN)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_OPEN && resultCode == RESULT_OK) data?.data?.let { openUri(it) }
    }

    /** What a file turns into: a web page, or a PDF drawn natively. */
    private sealed interface Content {
        class Html(val html: String) : Content
        class Pdf(val document: PdfDocument) : Content
    }

    private fun openUri(uri: Uri, pdfPosition: Double = 0.0) {
        val previousUri = currentUri
        currentUri = uri
        val wasLoaded = pageLoaded
        pageLoaded = false
        invalidateOptionsMenu()
        spinner.visibility = View.VISIBLE
        val name = displayName(uri)
        worker.execute {
            val result = try {
                Result.success(load(uri, name))
            } catch (e: Exception) {
                Result.failure(e)
            } catch (e: OutOfMemoryError) {
                Result.failure(UnsupportedFormat(getString(R.string.error_too_large)))
            } catch (e: StackOverflowError) {
                Result.failure(UnsupportedFormat(getString(R.string.error_too_large)))
            }
            runOnUiThread {
                if (isDestroyed) {
                    (result.getOrNull() as? Content.Pdf)?.document?.close()
                    return@runOnUiThread
                }
                result.onSuccess { content ->
                    docTitle = name
                    actionBar?.subtitle = null
                    title = name
                    empty.visibility = View.GONE
                    if (content is Content.Pdf) {
                        showPdf(content.document, pdfPosition)
                        return@onSuccess
                    }
                    val html = (content as Content.Html).html
                    shownPdf = null
                    pdf.release()
                    pdf.visibility = View.GONE
                    web.visibility = View.VISIBLE
                    pageSizePt = Regex("name=\"or-page-pt\" content=\"([0-9.]+)x([0-9.]+)\"").find(html)?.let { it.groupValues[1].toDouble() to it.groupValues[2].toDouble() }
                    web.loadDataWithBaseURL(Fonts.BASE_URL, darken(html), "text/html", "utf-8", null)
                }.onFailure { e ->
                    spinner.visibility = View.GONE
                    // the previous document, if any, is still on screen
                    pageLoaded = wasLoaded
                    if (currentUri == uri) currentUri = previousUri
                    invalidateOptionsMenu()
                    val msg = if (e is UnsupportedFormat) e.message else getString(R.string.error_read, e.message ?: e.javaClass.simpleName)
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showPdf(document: PdfDocument, position: Double) {
        shownPdf = document
        web.visibility = View.GONE
        web.loadUrl("about:blank")
        pdf.visibility = View.VISIBLE
        pdf.show(document, position)
        pageSizePt = document.sizes[0].let { (w, h) -> w.toDouble() to h.toDouble() }
        pageLoaded = true
        spinner.visibility = View.GONE
        invalidateOptionsMenu()
    }

    /** Dark mode for documents: invert the page and turn pictures back, never for printing. */
    private fun darken(html: String): String {
        if (!(Prefs.isDark(this) && Prefs.darkDocuments(this))) return html
        val css = "html{filter:invert(1) hue-rotate(180deg)}img,svg{filter:invert(1) hue-rotate(180deg)}@media print{html,img,svg{filter:none}}"
        return html.replaceFirst("</style>", "$css</style>")
    }

    private class UnsupportedFormat(msg: String) : Exception(msg)

    private fun load(uri: Uri, name: String): Content {
        val tmp = File.createTempFile("open", null, cacheDir)
        try {
            contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                ?: throw IllegalStateException("Cannot open file")
            val head = ByteArray(PdfDocument.HEADER_BYTES)
            java.io.DataInputStream(tmp.inputStream()).use { try { it.readFully(head) } catch (_: java.io.EOFException) {} }
            val zip = head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
            if (!zip && !Cfb.hasMagic(head) && PdfDocument.hasMagic(head)) return Content.Pdf(openPdf(tmp))
            return Content.Html(convert(tmp, head, name))
        } finally {
            tmp.delete() // an open PDF keeps reading through its descriptor
        }
    }

    private fun openPdf(file: File): PdfDocument = try {
        PdfDocument(file)
    } catch (e: SecurityException) { // needs a password
        throw UnsupportedFormat(getString(R.string.error_encrypted))
    }

    private fun convert(tmp: File, head: ByteArray, name: String): String {
        if (Cfb.hasMagic(head)) return convertLegacy(tmp, name)
        val pkg = try {
            OoxmlPackage(tmp)
        } catch (e: java.util.zip.ZipException) {
            throw UnsupportedFormat(getString(R.string.error_unsupported))
        }
        pkg.use {
            return when {
                it.has("word/document.xml") -> DocxConverter.toHtml(it, name)
                it.has("xl/workbook.xml") -> XlsxConverter.toHtml(it, name)
                it.has("ppt/presentation.xml") -> PptxConverter.toHtml(it, name)
                else -> throw UnsupportedFormat(getString(R.string.error_unsupported))
            }
        }
    }

    private fun convertLegacy(file: File, name: String): String {
        val cfb = Cfb.parse(file.readBytes())
        return when {
            cfb.hasStream("EncryptedPackage") -> throw UnsupportedFormat(getString(R.string.error_encrypted))
            cfb.hasStream("WordDocument") -> DocConverter.toHtml(cfb, name)
            cfb.hasStream("Workbook") || cfb.hasStream("Book") -> XlsConverter.toHtml(cfb, name)
            cfb.hasStream("PowerPoint Document") -> PptConverter.toHtml(cfb, name)
            else -> throw UnsupportedFormat(getString(R.string.error_unsupported))
        }
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { return it }
        }
        return uri.lastPathSegment ?: "document"
    }

    /** Opens the system print dialog, whose "Save as PDF" target writes the PDF. */
    private fun exportPdf() {
        if (!pageLoaded) return
        val pm = getSystemService(PRINT_SERVICE) as PrintManager
        val jobName = docTitle.substringBeforeLast('.').ifEmpty { "document" }
        val attrs = PrintAttributes.Builder().apply {
            // print on a page of the document's own size, without margins, so printed pages equal the pages on screen
            pageSizePt?.let { (w, h) ->
                setMediaSize(PrintAttributes.MediaSize("doc", docTitle.ifEmpty { "Document" }, Math.round(w / 72 * 1000).toInt(), Math.round(h / 72 * 1000).toInt()))
                setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            }
        }.build()
        val adapter = shownPdf?.let { PdfPrintAdapter(it.dupSource(), jobName, it.sizes.size) } ?: web.createPrintDocumentAdapter(jobName)
        pm.print(jobName, adapter, attrs)
    }

    override fun onDestroy() {
        pdf.destroy()
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val REQ_OPEN = 1
        private const val MENU_OPEN = 1
        private const val MENU_PDF = 2
        private const val MENU_SETTINGS = 3
        private const val REQ_SETTINGS = 2
        private const val MIME_PDF = "application/pdf"
        private const val MIME_DOC = "application/msword"
        private const val MIME_XLS = "application/vnd.ms-excel"
        private const val MIME_PPT = "application/vnd.ms-powerpoint"
        private const val MIME_DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        private const val MIME_XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        private const val MIME_PPTX = "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    }
}
