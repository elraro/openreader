package eu.elraro.openreader

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.OverScroller
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Scrolls and zooms the pages of a [PdfDocument]. Whole pages are drawn once at fit-width size and cached; when zoomed in,
 * the visible area is drawn again at the exact zoom as soon as the movement stops, so text is sharp at any size without
 * ever holding a whole enlarged page in memory.
 */
class PdfView(context: Context) : View(context) {
    /** Called with the current page (from 1) and the page count. */
    var onPage: ((Int, Int) -> Unit)? = null

    /** Shows pages inverted, keeping hues. */
    var dark = false
        set(v) { field = v; bitmapPaint.colorFilter = if (v) INVERT else null; pagePaint.color = if (v) Color.BLACK else Color.WHITE; invalidate() }

    private class Patch(val bitmap: Bitmap, val zoom: Double, val x: Double, val y: Double)

    private val density = resources.displayMetrics.density
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pagePaint = Paint().apply { color = Color.WHITE }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99808080.toInt() }

    private var doc: PdfDocument? = null
    private var layout: PdfLayout? = null
    private var pendingPosition = 0.0
    private var zoom = 1.0
    private var offX = 0.0
    private var offY = 0.0
    private var shownPage = -1

    private val cache = object : LruCache<Int, Bitmap>(1) {
        override fun sizeOf(key: Int, value: Bitmap) = value.byteCount
    }
    private var maxPagePixels = 1.0
    private val pending = HashSet<Int>()
    private val failed = HashSet<Int>()
    private var patch: Patch? = null

    // read by the worker to skip requests that are no longer needed
    @Volatile private var generation = 0
    @Volatile private var patchRequest = 0
    @Volatile private var wanted = 0..0

    fun show(document: PdfDocument, position: Double) {
        release()
        doc = document
        pendingPosition = position
        zoom = 1.0
        offX = 0.0
        shownPage = -1
        relayout()
    }

    /** Closes the document, after any page being drawn. */
    fun release() {
        val old = doc ?: return
        doc = null
        layout = null
        reset()
        invalidate()
        worker.execute { old.close() }
    }

    /** Releases the document and the drawing thread; the view can't be used afterwards. */
    fun destroy() {
        release()
        worker.shutdown()
    }

    /** The place at the top of the view, as in [PdfLayout.positionAt]. */
    fun position(): Double = layout?.positionAt(offY / zoom) ?: pendingPosition

    private fun reset() {
        generation++
        patchRequest++
        scroller.forceFinished(true)
        zoomAnimator?.cancel()
        main.removeCallbacks(sharpen)
        cache.evictAll()
        pending.clear()
        failed.clear()
        patch = null
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (layout != null) pendingPosition = position()
        relayout()
    }

    private fun relayout() {
        val d = doc ?: return
        if (width == 0 || height == 0) return
        reset()
        val budget = maxOf(Runtime.getRuntime().maxMemory() / 4, width.toLong() * height * 4 * 3).coerceAtMost(Int.MAX_VALUE.toLong())
        cache.resize(budget.toInt())
        maxPagePixels = budget / 4.0 / 6
        val l = PdfLayout(d.sizes, width, 8.0 * density)
        layout = l
        offX = offX.coerceAtLeast(0.0)
        offY = l.offsetOf(pendingPosition) * zoom
        moved()
    }

    /** Clamps the offsets after any change, and asks for a sharp redraw once things stay still. */
    private fun moved() {
        val l = layout ?: return
        offX = PdfLayout.clamp(offX, l.width * zoom, width.toDouble())
        offY = PdfLayout.clamp(offY, l.height * zoom, height.toDouble())
        val atEnd = l.height * zoom > height && offY >= l.height * zoom - height - 1
        val page = if (atEnd) l.heights.size - 1 else l.pageAt((offY + height / 2.0) / zoom)
        if (page != shownPage) {
            shownPage = page
            // posted: this may run during a layout pass, when the title bar's own layout request would be lost
            main.post { if (layout === l && shownPage == page) onPage?.invoke(page + 1, l.heights.size) }
        }
        patchRequest++
        main.removeCallbacks(sharpen)
        main.postDelayed(sharpen, 100)
        invalidate()
    }

    private fun setZoom(z: Double, focusX: Double, focusY: Double) {
        val next = z.coerceIn(1.0, MAX_ZOOM)
        val k = next / zoom
        offX = PdfLayout.zoomed(offX, focusX, k)
        offY = PdfLayout.zoomed(offY, focusY, k)
        zoom = next
        moved()
    }

    // --- drawing ---

    private fun visiblePages(l: PdfLayout) = l.pageAt(offY / zoom)..l.pageAt((offY + height) / zoom)

    /** Scale of a page's cached bitmap relative to fit-width; below 1 only for extremely tall pages. */
    private fun cachedScale(l: PdfLayout, page: Int) = minOf(1.0, sqrt(maxPagePixels / (l.width * l.heights[page])))

    override fun onDraw(canvas: Canvas) {
        val l = layout ?: return
        val visible = visiblePages(l)
        wanted = maxOf(0, visible.first - 1)..minOf(l.heights.size - 1, visible.last + 1)
        val dst = RectF()
        for (i in visible) {
            val top = l.tops[i] * zoom - offY
            dst.set((-offX).toFloat(), top.toFloat(), (l.width * zoom - offX).toFloat(), (top + l.heights[i] * zoom).toFloat())
            canvas.drawRect(dst, pagePaint)
            val b = cache.get(i)
            if (b != null) canvas.drawBitmap(b, null, dst, bitmapPaint) else requestPage(l, i)
        }
        for (i in wanted) if (cache.get(i) == null) requestPage(l, i)
        patch?.let { p ->
            val k = zoom / p.zoom
            val x = p.x * k - offX
            val y = p.y * k - offY
            dst.set(x.toFloat(), y.toFloat(), (x + p.bitmap.width * k).toFloat(), (y + p.bitmap.height * k).toFloat())
            canvas.drawBitmap(p.bitmap, null, dst, bitmapPaint)
        }
        thumb(l)?.let { canvas.drawRoundRect(it, it.width() / 2, it.width() / 2, thumbPaint) }
    }

    private fun requestPage(l: PdfLayout, page: Int) {
        val d = doc ?: return
        if (page in failed || !pending.add(page)) return
        val gen = generation
        val scale = cachedScale(l, page)
        val w = maxOf(1, (l.width * scale).toInt())
        val h = maxOf(1, (l.heights[page] * scale).toInt())
        worker.execute {
            var error = false
            val b = if (gen != generation || page !in wanted) null else try {
                val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                b.eraseColor(Color.WHITE)
                val (pw, ph) = d.sizes[page]
                val m = Matrix().apply { setScale(w / pw.toFloat(), h / ph.toFloat()) }
                if (d.render(page, b, Rect(0, 0, w, h), m)) b else null
            } catch (_: Exception) {
                error = true; null
            } catch (_: OutOfMemoryError) {
                error = true; null
            }
            main.post {
                if (gen != generation) return@post
                pending.remove(page)
                if (error) failed.add(page)
                if (b != null) cache.put(page, b)
                invalidate() // asks again if the page came back into view meanwhile
            }
        }
    }

    /** Draws the visible area at the exact zoom, unless the cached pages are already that sharp. */
    private val sharpen = Runnable {
        val l = layout ?: return@Runnable
        val d = doc ?: return@Runnable
        val pages = visiblePages(l)
        if (pages.all { cachedScale(l, it) >= zoom * 0.99 }) { patch = null; invalidate(); return@Runnable }
        val request = ++patchRequest
        val z = zoom
        val x = offX
        val y = offY
        val w = width
        val h = height
        worker.execute {
            if (request != patchRequest) return@execute
            val b = try {
                val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(b)
                val white = Paint().apply { color = Color.WHITE }
                for (i in pages) {
                    val left = -x
                    val top = l.tops[i] * z - y
                    val pageW = l.width * z
                    val pageH = l.heights[i] * z
                    val clip = Rect(floor(left).toInt(), floor(top).toInt(), ceil(left + pageW).toInt(), ceil(top + pageH).toInt())
                    if (!clip.intersect(0, 0, w, h)) continue
                    c.drawRect(clip, white)
                    val (pw, ph) = d.sizes[i]
                    val m = Matrix().apply {
                        setScale((pageW / pw).toFloat(), (pageH / ph).toFloat())
                        postTranslate(left.toFloat(), top.toFloat())
                    }
                    try {
                        if (!d.render(i, b, clip, m)) return@execute
                    } catch (_: Exception) {} // a damaged page stays blank
                }
                b
            } catch (_: OutOfMemoryError) {
                return@execute // the enlarged cached page stays on screen
            }
            main.post { if (request == patchRequest) { patch = Patch(b, z, x, y); invalidate() } }
        }
    }

    // --- movement ---

    private val scroller = OverScroller(context)
    private var zoomAnimator: ValueAnimator? = null
    private var thumbGrab: Float? = null

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            offX = scroller.currX.toDouble()
            offY = scroller.currY.toDouble()
            moved()
        }
    }

    private val scaling = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            setZoom(zoom * d.scaleFactor, d.focusX.toDouble(), d.focusY.toDouble())
            return true
        }
    }).apply { isQuickScaleEnabled = false } // double tap is used for zooming in one step

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true)
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            offX += dx
            offY += dy
            moved()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            val l = layout ?: return false
            val maxX = maxOf(0, (l.width * zoom - width).toInt())
            val maxY = (l.height * zoom - height).toInt()
            if (maxY <= 0 && maxX == 0) return false
            // content shorter than the view is centred, so its offset is negative and must not move
            val y = offY.toInt()
            scroller.fling(offX.toInt(), y, -vx.toInt(), -vy.toInt(), 0, maxX, if (maxY > 0) 0 else y, if (maxY > 0) maxY else y)
            postInvalidateOnAnimation()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            zoomAnimator?.cancel()
            val target = if (zoom > 1.05) 1.0 else 2.5
            zoomAnimator = ValueAnimator.ofFloat(zoom.toFloat(), target.toFloat()).apply {
                duration = 200
                addUpdateListener { setZoom((it.animatedValue as Float).toDouble(), e.x.toDouble(), e.y.toDouble()) }
                start()
            }
            return true
        }
    })

    /** Handle at the right edge to move quickly through long documents; none when a few swipes are enough. */
    private fun thumb(l: PdfLayout): RectF? {
        val range = l.height * zoom - height
        if (range < height * 3.0) return null
        val h = 48 * density
        val y = (offY / range * (height - h)).toFloat()
        return RectF(width - 10 * density, y, width - 4 * density, y + h)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val l = layout ?: return false
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            thumbGrab = thumb(l)?.takeIf { e.x > width - 32 * density && e.y in it.top..it.bottom }?.let { e.y - it.top }
            if (thumbGrab != null) scroller.forceFinished(true)
        }
        thumbGrab?.let { grab ->
            offY = (e.y - grab) / (height - 48 * density).toDouble() * (l.height * zoom - height)
            moved()
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) thumbGrab = null
            return true
        }
        scaling.onTouchEvent(e)
        gestures.onTouchEvent(e)
        return true
    }

    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.actionMasked != MotionEvent.ACTION_SCROLL) return super.onGenericMotionEvent(e)
        offY -= e.getAxisValue(MotionEvent.AXIS_VSCROLL) * 64.0 * density
        moved()
        return true
    }

    companion object {
        private const val MAX_ZOOM = 8.0

        /** invert(1) hue-rotate(180deg), the same as dark mode for the other documents. */
        private val INVERT = ColorMatrixColorFilter(floatArrayOf(
            0.574f, -1.430f, -0.144f, 0f, 255f,
            -0.426f, -0.430f, -0.144f, 0f, 255f,
            -0.426f, -1.430f, 0.856f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f,
        ))
    }
}
