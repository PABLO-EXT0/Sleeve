package space.vortexmc.sleeve

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import kotlin.math.abs

/** Replaces parts of a photo with big squares of their average colour, so the detail is really gone from the saved picture. */
object Mosaics {
    /*
     * Text can be guessed back from squares smaller than its letters, by trying every letter and comparing the averages. On a
     * 1080 x 2340 screenshot a digit is about 22 pixels wide and 30 tall, and a 40th of the longer side is 58: every square mixes
     * two or three digits with the space around the line, which leaves far too little to compare. Small pictures hold text of about
     * 12 pixels, so there a square is at least 32 pixels. That only matters below 1280 pixels, where the preview is full size too.
     */
    private const val SHARE = 1 / 40f
    private const val PIXELS = 32f
    private const val ROWS = 16

    /** The smallest and biggest square for a [w] by [h] picture, in photo units. */
    fun least(w: Int, h: Int) = maxOf(SHARE, PIXELS / maxOf(w, h))
    fun most(w: Int, h: Int) = maxOf(0.15f, least(w, h))

    /** Returns [src] itself when there is nothing to hide, otherwise a new bitmap. */
    fun apply(src: Bitmap, marks: List<Mark.Mosaic>): Bitmap {
        var out: Bitmap? = null
        val paint = Paint().apply { isAntiAlias = false; blendMode = BlendMode.SRC }
        var i = 0
        while (i < marks.size) {
            val size = marks[i].square
            val squares = Squares(src.width, src.height, size)
            while (i < marks.size && marks[i].square == size) squares.cover(marks[i++])
            if (!squares.any) continue
            val to = out ?: src.copy(src.config?.takeIf { it != Bitmap.Config.HARDWARE } ?: Bitmap.Config.ARGB_8888, true).also {
                out = it
                // The brightness map of an HDR photo is a small picture of its own, faces and all.
                if (Build.VERSION.SDK_INT >= 34) it.gainmap = null
            }
            // Always the average of the original, so squares on top of squares bring nothing back.
            val colors = squares.colors(src)
            val c = Canvas(to)
            squares.each { n, x, y ->
                paint.color = colors[n]
                c.drawRect(squares.x(x).toFloat(), squares.y(y).toFloat(), squares.x(x + 1).toFloat(), squares.y(y + 1).toFloat(), paint)
            }
        }
        return out ?: src
    }

    /**
     * The grid over a [w] by [h] picture and which of its squares are covered. A whole number of squares fits each side, stretched
     * a little, because a cut off square at the edge would be the average of only a few pixels.
     */
    class Squares(private val w: Int, private val h: Int, square: Float) {
        // Worked out from the size of the preview, also for the full photo, so rounding can never make the two differ.
        private val long = maxOf(w, h)
        private val shown = minOf(long, EditorActivity.PREVIEW)
        private val wide = maxOf(1L, w.toLong() * shown / long).toFloat() / shown
        private val tall = maxOf(1L, h.toLong() * shown / long).toFloat() / shown
        private val side = maxOf(square, least(w, h))
        val across = maxOf(1, (wide / side + 0.001f).toInt())
        val down = maxOf(1, (tall / side + 0.001f).toInt())
        private val cw = wide / across
        private val ch = tall / down
        private val covered = BooleanArray(across * down)
        val any get() = covered.any { it }

        fun x(i: Int) = (i.toLong() * w / across).toInt()
        fun y(j: Int) = (j.toLong() * h / down).toInt()
        operator fun get(n: Int) = covered[n]
        fun coverAll() = covered.fill(true)
        fun clear() = covered.fill(false)
        inline fun each(block: (n: Int, x: Int, y: Int) -> Unit) { for (y in 0 until down) for (x in 0 until across) if (this[y * across + x]) block(y * across + x, x, y) }

        fun cover(m: Mark.Mosaic) {
            val p = m.points
            if (m.width <= 0) box(corners(p)) else if (p.size >= 2) for (i in 0..maxOf(0, p.size - 4) step 2) {
                val j = minOf(i + 2, p.size - 2)
                line(p[i], p[i + 1], p[j], p[j + 1], m.width)
            }
        }

        /** Covers every square that a round brush touches on its way from a to b. */
        fun line(ax: Float, ay: Float, bx: Float, by: Float, width: Float) {
            val r = width / 2
            near(minOf(ax, bx) - r, minOf(ay, by) - r, maxOf(ax, bx) + r, maxOf(ay, by) + r) { l, t, rt, b ->
                val dx = bx - ax; val dy = by - ay; val length = dx * dx + dy * dy
                fun apart(px: Float, py: Float): Float {
                    val k = if (length == 0f) 0f else (((px - ax) * dx + (py - ay) * dy) / length).coerceIn(0f, 1f)
                    val x = ax + k * dx - px; val y = ay + k * dy - py
                    return x * x + y * y
                }
                fun toSquare(px: Float, py: Float): Float { val x = maxOf(l - px, 0f, px - rt); val y = maxOf(t - py, 0f, py - b); return x * x + y * y }
                fun sideOf(px: Float, py: Float) = dx * (py - ay) - dy * (px - ax)
                val s1 = sideOf(l, t); val s2 = sideOf(rt, t); val s3 = sideOf(l, b); val s4 = sideOf(rt, b)
                val crosses = minOf(ax, bx) <= rt && maxOf(ax, bx) >= l && minOf(ay, by) <= b && maxOf(ay, by) >= t &&
                    minOf(minOf(s1, s2), minOf(s3, s4)) <= 0 && maxOf(maxOf(s1, s2), maxOf(s3, s4)) >= 0
                crosses || minOf(toSquare(ax, ay), toSquare(bx, by)) <= r * r ||
                    minOf(minOf(apart(l, t), apart(rt, t)), minOf(apart(l, b), apart(rt, b))) <= r * r
            }
        }

        /** Covers every square that touches a box, which may be turned. [p] holds its four corners in order. */
        fun box(p: List<Float>) {
            if (p.size < 8) return
            near(minOf(minOf(p[0], p[2]), minOf(p[4], p[6])), minOf(minOf(p[1], p[3]), minOf(p[5], p[7])), maxOf(maxOf(p[0], p[2]), maxOf(p[4], p[6])), maxOf(maxOf(p[1], p[3]), maxOf(p[5], p[7]))) { l, t, r, b ->
                fun between(dx: Float, dy: Float): Boolean {
                    val q1 = p[0] * dx + p[1] * dy; val q2 = p[2] * dx + p[3] * dy; val q3 = p[4] * dx + p[5] * dy; val q4 = p[6] * dx + p[7] * dy
                    val mid = (l + r) / 2 * dx + (t + b) / 2 * dy; val half = (r - l) / 2 * abs(dx) + (b - t) / 2 * abs(dy)
                    return minOf(minOf(q1, q2), minOf(q3, q4)) <= mid + half && maxOf(maxOf(q1, q2), maxOf(q3, q4)) >= mid - half
                }
                between(p[2] - p[0], p[3] - p[1]) && between(p[6] - p[0], p[7] - p[1])
            }
        }

        /** Asks [touches] about the squares around an area. They are taken a preview pixel too big, for what rounding may move. */
        private inline fun near(l: Float, t: Float, r: Float, b: Float, touches: (l: Float, t: Float, r: Float, b: Float) -> Boolean) {
            val more = 1f / shown
            val i1 = ((l - more) / cw).toInt().coerceAtLeast(0); val i2 = minOf(across - 1f, (r + more) / cw)
            val j1 = ((t - more) / ch).toInt().coerceAtLeast(0); val j2 = minOf(down - 1f, (b + more) / ch)
            if (i2 < 0 || j2 < 0) return
            for (j in j1..j2.toInt()) for (i in i1..i2.toInt()) if (!covered[j * across + i])
                covered[j * across + i] = touches(i * cw - more, j * ch - more, (i + 1) * cw + more, (j + 1) * ch + more)
        }

        /** The average colour of [src] in each covered square. Reads a few rows at a time, so it needs no second copy of a big photo. */
        fun colors(src: Bitmap): IntArray {
            val out = IntArray(across * down)
            val rows = IntArray(w * ROWS)
            val sums = LongArray(across * 4)
            for (j in 0 until down) {
                val first = (0 until across).firstOrNull { covered[j * across + it] } ?: continue
                val last = (across - 1 downTo first).first { covered[j * across + it] }
                val left = x(first); val span = x(last + 1) - left; val bottom = y(j + 1)
                sums.fill(0)
                for (top in y(j) until bottom step ROWS) {
                    val count = minOf(ROWS, bottom - top)
                    src.getPixels(rows, 0, span, left, top, span, count)
                    for (i in first..last) if (covered[j * across + i]) {
                        var sa = 0L; var sr = 0L; var sg = 0L; var sb = 0L
                        for (k in 0 until count) for (n in k * span + x(i) - left until k * span + x(i + 1) - left) {
                            val v = rows[n]; val a = v ushr 24
                            sa += a; sr += (v shr 16 and 255) * a; sg += (v shr 8 and 255) * a; sb += (v and 255) * a
                        }
                        sums[i * 4] += sa; sums[i * 4 + 1] += sr; sums[i * 4 + 2] += sg; sums[i * 4 + 3] += sb
                    }
                }
                for (i in first..last) if (covered[j * across + i]) {
                    val a = sums[i * 4]; val count = (x(i + 1) - x(i)).toLong() * (bottom - y(j))
                    fun part(k: Int) = ((sums[i * 4 + k] + a / 2) / a).toInt()
                    if (a > 0) out[j * across + i] = Color.argb(((a + count / 2) / count).toInt(), part(1), part(2), part(3))
                }
            }
            return out
        }
    }

    /** The four corners of a box, also of one stored as two opposite corners. */
    fun corners(p: List<Float>) = if (p.size == 4) listOf(p[0], p[1], p[2], p[1], p[2], p[3], p[0], p[3]) else p
}
