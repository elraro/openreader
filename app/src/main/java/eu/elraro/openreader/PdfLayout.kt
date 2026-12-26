package eu.elraro.openreader

/** Pages stacked vertically, each as wide as the view. All values are pixels at zoom 1. */
class PdfLayout(sizes: List<Pair<Int, Int>>, val width: Int, val gap: Double) {
    val heights = DoubleArray(sizes.size) { width.toDouble() * sizes[it].second / sizes[it].first }
    val tops = DoubleArray(sizes.size)
    val height: Double

    init {
        var y = 0.0
        for (i in heights.indices) { tops[i] = y; y += heights[i] + gap }
        height = y - gap
    }

    /** The page at [y]; the gap below a page counts as that page. */
    fun pageAt(y: Double): Int {
        val i = tops.binarySearch(y)
        return (if (i >= 0) i else -i - 2).coerceIn(0, tops.size - 1)
    }

    /** Position as page index plus the fraction of that page above [y]; it means the same place at any width. */
    fun positionAt(y: Double): Double {
        val p = pageAt(y)
        return p + ((y - tops[p]) / heights[p]).coerceIn(0.0, 0.9999)
    }

    fun offsetOf(position: Double): Double {
        val p = position.toInt().coerceIn(0, tops.size - 1)
        return tops[p] + (position - p).coerceIn(0.0, 1.0) * heights[p]
    }

    companion object {
        /** Keeps a scroll offset inside the content, or centres content smaller than the view. */
        fun clamp(offset: Double, content: Double, view: Double): Double =
            if (content <= view) (content - view) / 2 else offset.coerceIn(0.0, content - view)

        /** New offset that keeps the content under [focus] in place when the zoom changes by [factor]. */
        fun zoomed(offset: Double, focus: Double, factor: Double): Double = (offset + focus) * factor - focus
    }
}
