package space.vortexmc.sleeve

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import java.io.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What is left out of one screenshot, in pixels of the common width. */
data class Trim(val top: Int = 0, val bottom: Int = 0) : Serializable

/**
 * A place where the next screenshot goes on. What is at height y of it was at y + [shift] in the one above, which was seen from [from]
 * to [to]. Heights are in the next one, and [at] is the best place to cut.
 */
data class Meeting(val shift: Int, val from: Int, val to: Int, val at: Int) : Serializable

/** What every line of a screenshot looks like, in few numbers. The right edge is left out, because a scroll bar moves there. */
class Lines(val height: Int, private val looks: ByteArray) {
    /** True for a line with something on it, which can be recognized. Empty lines are the same everywhere. */
    val busy = BooleanArray(height) { y -> val o = y * PARTS; var lo = 255; var hi = 0; for (i in o until o + PARTS) { val v = looks[i].toInt() and 255; if (v < lo) lo = v; if (v > hi) hi = v }; hi - lo > 8 }

    /** A little difference is allowed, because some screenshots are saved as JPEG, and some chats have a pattern behind them that stays in place. */
    fun same(y: Int, o: Lines, oy: Int): Boolean {
        val a = y * PARTS; val b = oy * PARTS
        var sum = 0
        for (i in 0 until PARTS) {
            val d = abs((looks[a + i].toInt() and 255) - (o.looks[b + i].toInt() and 255))
            if (d > 16) return false
            sum += d
        }
        return sum <= PARTS * 3
    }

    companion object {
        const val PARTS = 48

        fun of(b: Bitmap): Lines {
            val used = (b.width * 0.96f).toInt()
            val looks = ByteArray(b.height * PARTS)
            val row = IntArray(b.width)
            val part = IntArray(b.width) { min(PARTS - 1, it * PARTS / used) }
            val sum = IntArray(PARTS); val n = IntArray(PARTS)
            for (x in 0 until used) n[part[x]]++
            for (y in 0 until b.height) {
                b.getPixels(row, 0, b.width, 0, y, b.width, 1)
                sum.fill(0)
                for (x in 0 until used) { val c = row[x]; sum[part[x]] += ((c shr 16 and 255) * 77 + (c shr 8 and 255) * 151 + (c and 255) * 28) shr 8 }
                for (i in 0 until PARTS) looks[y * PARTS + i] = (sum[i] / max(1, n[i])).toByte()
            }
            return Lines(b.height, looks)
        }
    }
}

object Join {
    const val MOST = 20
    /** So many lines with something on them have to be the same. That is about one line of text. */
    private const val LEAST = 24

    /**
     * Finds out how far the screen was scrolled between two screenshots. Bars that stay at the top and bottom of the screen don't matter,
     * because they don't move along. Null if nothing fits, or if it fits in several places equally well.
     */
    fun meet(above: Lines, below: Lines): Meeting? {
        var best: Meeting? = null; var most = 0f; var second = 0f
        for (shift in 4 until above.height - LEAST) {
            val n = min(below.height, above.height - shift)
            // The longest stretch that is the same. A few lines may differ, such as a moving picture, but they count against it.
            var score = 0f; var from = 0; var busy = 0
            var top = 0f; var a = 0; var b = 0; var full = 0
            for (y in 0 until n) {
                if (above.same(y + shift, below, y)) { if (below.busy[y]) { score += 1f; busy++ } else score += 0.02f } else score -= 4f
                if (score <= 0f) { score = 0f; from = y + 1; busy = 0 }
                if (score > top) { top = score; a = from; b = y + 1; full = busy }
            }
            if (full < LEAST) continue
            if (top > most) {
                // Next to the right place it is almost right too.
                if (best != null && abs(best.shift - shift) > 3) second = max(second, most)
                most = top; best = Meeting(shift, a, b, 0)
            } else if (best != null && abs(best.shift - shift) > 3) second = max(second, top)
        }
        val m = best ?: return null
        if (second > most * 0.9f) return null
        return m.copy(at = quiet(below, m))
    }

    /** An empty line near the middle, where a cut can't be seen at all. */
    private fun quiet(l: Lines, m: Meeting): Int {
        val mid = (m.from + m.to) / 2
        for (d in 0..(m.to - m.from) / 4) for (y in intArrayOf(mid - d, mid + d)) if (y in m.from until m.to && !l.busy[y]) return y
        return mid
    }

    /** The cuts that go with these meetings. Where there is none, nothing is cut. */
    fun trims(heights: List<Int>, met: List<Meeting?>): List<Trim> = heights.indices.map { i ->
        val top = met.getOrNull(i - 1)?.at ?: 0
        val bottom = met.getOrNull(i)?.let { heights[i] - (it.at + it.shift) } ?: 0
        // With a lot of overlap, the cuts at both ends of a screenshot could meet.
        if (top + bottom > heights[i] - 1) Trim(min(top, heights[i] - 1), max(0, heights[i] - 1 - min(top, heights[i] - 1))) else Trim(top, bottom)
    }

    /** How far off join [i] is. 0 is perfect. Null if nobody knows. */
    fun off(i: Int, heights: List<Int>, trims: List<Trim>, met: List<Meeting?>): Int? = met[i]?.let { (heights[i] - trims[i].bottom) - (trims[i + 1].top + it.shift) }

    fun tall(heights: List<Int>, trims: List<Trim>) = heights.indices.sumOf { heights[it] - trims[it].top - trims[it].bottom }

    /** Draws one screenshot after the other, so only one of them has to be in memory. Whole pixels stay whole if [k] is 1. */
    fun draw(c: Canvas, width: Int, heights: List<Int>, trims: List<Trim>, k: Float, shot: (Int) -> Bitmap) {
        val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        var y = 0
        for (i in heights.indices) {
            val n = heights[i] - trims[i].top - trims[i].bottom
            val b = shot(i)
            val s = b.width / width.toFloat()
            val from = Rect(0, (trims[i].top * s).roundToInt(), b.width, ((trims[i].top + n) * s).roundToInt().coerceAtMost(b.height))
            p.isFilterBitmap = k != 1f || s != 1f
            c.drawBitmap(b, from, RectF(0f, (y * k).roundToInt().toFloat(), (width * k).roundToInt().toFloat(), ((y + n) * k).roundToInt().toFloat()), p)
            y += n
        }
    }
}
