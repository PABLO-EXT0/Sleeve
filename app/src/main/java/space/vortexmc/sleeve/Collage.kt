package space.vortexmc.sleeve

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import java.io.Serializable
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** How a collage is divided: a place for one photo, or two parts next to or below each other. */
sealed class Part : Serializable
data class Spot(val photo: Int) : Part()
/** [at] is how much of it the [first] part gets. */
data class Cut(val down: Boolean, val at: Float, val first: Part, val second: Part) : Part()

/** What is seen of a photo in its place. [x] and [y] go from 0 to 1 across what doesn't fit in. Turns are quarters to the right, and the mirror comes after them. */
data class Shown(val zoom: Float = 1f, val x: Float = 0.5f, val y: Float = 0.5f, val turns: Int = 0, val mirror: Boolean = false) : Serializable {
    fun turned() = if (mirror) copy(turns = (turns + 3) % 4, x = 1 - y, y = x) else copy(turns = (turns + 1) % 4, x = 1 - y, y = x)
    fun mirrored() = copy(mirror = !mirror, x = 1 - x)
}

/** [gap] and [round] are parts of the shorter side, so the saved picture looks like the one on the screen. */
data class Collage(val part: Part, val shown: List<Shown>, val shape: Float = 3 / 4f, val gap: Float = 0.02f, val round: Float = 0f, val color: Int = Color.WHITE) : Serializable {
    fun show(photo: Int, s: Shown) = copy(shown = shown.toMutableList().also { it[photo] = s })
    /** Moves a line. [path] says how to get to it: a for the first part, b for the second. */
    fun move(path: String, to: Float) = copy(part = move(part, path, to))
    private fun move(p: Part, path: String, to: Float): Part = when {
        p !is Cut -> p
        path.isEmpty() -> p.copy(at = to)
        path[0] == 'a' -> p.copy(first = move(p.first, path.drop(1), to))
        else -> p.copy(second = move(p.second, path.drop(1), to))
    }
}

object Collages {
    const val MOST = 9
    class Place(val photo: Int, val at: RectF)
    /** A line that can be dragged, in the middle of [across]. */
    class Line(val path: String, val cut: Cut, val across: RectF)

    private fun side(vararg p: Part): Part = many(false, p.toList())
    private fun below(vararg p: Part): Part = many(true, p.toList())
    /** Parts of the same size. */
    private fun many(down: Boolean, p: List<Part>): Part = if (p.size == 1) p[0] else Cut(down, 1f / p.size, p[0], many(down, p.drop(1)))
    private infix fun Part.with(at: Float): Part = (this as Cut).copy(at = at)
    private fun row(from: Int, n: Int) = many(false, List(n) { Spot(from + it) })
    private fun line(from: Int, n: Int) = many(true, List(n) { Spot(from + it) })
    /** Rows with this many photos each. */
    private fun rows(vararg n: Int): Part { var i = 0; return many(true, n.map { k -> row(i, k).also { i += k } }) }
    private fun lines(vararg n: Int): Part { var i = 0; return many(false, n.map { k -> line(i, k).also { i += k } }) }

    /** The ways to place [n] photos, the plainest first. */
    fun layouts(n: Int): List<Part> = when (n) {
        2 -> listOf(row(0, 2), line(0, 2), row(0, 2) with 0.65f, line(0, 2) with 0.65f)
        3 -> listOf(side(Spot(0), line(1, 2)) with 0.6f, below(Spot(0), row(1, 2)) with 0.6f, row(0, 3), line(0, 3), side(line(0, 2), Spot(2)) with 0.4f)
        4 -> listOf(rows(2, 2), side(Spot(0), line(1, 3)) with 0.65f, below(Spot(0), row(1, 3)) with 0.65f, below(row(0, 2) with 0.62f, row(2, 2) with 0.38f), side(line(0, 2) with 0.62f, line(2, 2) with 0.38f), line(0, 4))
        5 -> listOf(rows(2, 3) with 0.56f, lines(2, 3) with 0.56f, below(Spot(0), side(line(1, 2), line(3, 2))), side(Spot(0), line(1, 4)) with 0.7f, below(Spot(0), row(1, 4)) with 0.7f)
        6 -> listOf(rows(2, 2, 2), rows(3, 3), rows(1, 2, 3), lines(2, 2, 2), side(Spot(0), below(row(1, 1), below(row(2, 2), row(4, 2)))) with 0.45f)
        7 -> listOf(rows(2, 3, 2), rows(1, 3, 3), lines(2, 3, 2), rows(3, 1, 3), rows(3, 4))
        8 -> listOf(rows(2, 2, 2, 2), rows(3, 2, 3), lines(3, 2, 3), rows(2, 3, 3), rows(4, 4))
        9 -> listOf(rows(3, 3, 3), rows(2, 3, 4), rows(4, 1, 4), lines(2, 3, 4), rows(1, 4, 4))
        else -> error("$n photos")
    }

    /** Where everything goes in a picture of [w] by [h]. The places are whole pixels, so photos without a gap touch each other. */
    fun places(c: Collage, w: Float, h: Float, line: (Line) -> Unit = {}): List<Place> {
        val gap = c.gap * min(w, h) / 2
        val out = ArrayList<Place>()
        fun go(p: Part, r: RectF, path: String) {
            when (p) {
                is Spot -> {
                    val l = (r.left + gap).roundToInt(); val t = (r.top + gap).roundToInt()
                    out += Place(p.photo, RectF(l.toFloat(), t.toFloat(), max(l + 1, (r.right - gap).roundToInt()).toFloat(), max(t + 1, (r.bottom - gap).roundToInt()).toFloat()))
                }
                is Cut -> {
                    val m = if (p.down) r.top + r.height() * p.at else r.left + r.width() * p.at
                    go(p.first, if (p.down) RectF(r.left, r.top, r.right, m) else RectF(r.left, r.top, m, r.bottom), path + "a")
                    go(p.second, if (p.down) RectF(r.left, m, r.right, r.bottom) else RectF(m, r.top, r.right, r.bottom), path + "b")
                    line(Line(path, p, r))
                }
            }
        }
        go(c.part, RectF(gap, gap, w - gap, h - gap), "")
        return out
    }

    /** How a photo of [pw] by [ph] lies in [r], and in [over] how much of it doesn't fit in each way. */
    fun lay(pw: Int, ph: Int, s: Shown, r: RectF, over: FloatArray? = null): Matrix {
        val flat = s.turns % 2 == 1
        val w = (if (flat) ph else pw).toFloat(); val h = (if (flat) pw else ph).toFloat()
        val k = max(r.width() / w, r.height() / h) * s.zoom
        val ox = w * k - r.width(); val oy = h * k - r.height()
        over?.let { it[0] = ox; it[1] = oy }
        return Matrix().apply {
            setTranslate(-pw / 2f, -ph / 2f)
            postRotate(90f * s.turns)
            postScale(if (s.mirror) -k else k, k)
            postTranslate(r.left + w * k / 2 - ox * s.x, r.top + h * k / 2 - oy * s.y)
        }
    }

    /** Draws one photo after the other, so only one of them has to be in memory. */
    fun draw(c: Canvas, w: Float, h: Float, collage: Collage, photo: (Int, RectF) -> Bitmap?) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        p.color = collage.color; c.drawRect(0f, 0f, w, h, p)
        val round = collage.round * min(w, h)
        for (place in places(collage, w, h)) {
            val b = photo(place.photo, place.at)
            if (b == null) { p.shader = null; p.color = 0x33808080 } else {
                p.color = Color.BLACK
                p.shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(lay(b.width, b.height, collage.shown[place.photo], place.at)) }
            }
            val r = min(round, min(place.at.width(), place.at.height()) / 2)
            c.drawRoundRect(place.at, r, r, p)
        }
    }

    /** The longer side of the saved picture: as sharp as the best photo in it, but not so big that phones struggle with it. */
    fun side(collage: Collage, sizes: List<Pair<Int, Int>>): Int {
        val w = if (collage.shape >= 1) 1000f else 1000f * collage.shape
        val best = places(collage, w, w / collage.shape).maxOf { p ->
            val (pw, ph) = sizes[p.photo]
            val m = FloatArray(9).also { lay(pw, ph, collage.shown[p.photo], p.at).getValues(it) }
            1 / max(kotlin.math.abs(m[Matrix.MSCALE_X]), kotlin.math.abs(m[Matrix.MSKEW_X]))
        }
        return (1000 * best).toInt().coerceIn(2000, 4096)
    }

    /** Null if a photo can't be read. */
    fun make(c: Context, collage: Collage, uris: List<Uri>, sizes: List<Pair<Int, Int>>, tick: (Int) -> Boolean): Bitmap? {
        val long = side(collage, sizes)
        val w = if (collage.shape >= 1) long else (long * collage.shape).roundToInt()
        val h = if (collage.shape >= 1) (long / collage.shape).roundToInt() else long
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        var n = 0
        var last: Bitmap? = null
        val whole = Canvas(out)
        try {
            draw(whole, w.toFloat(), h.toFloat(), collage) { i, r ->
                last?.recycle(); last = null
                if (!tick(n++)) throw Stopped()
                val s = collage.shown[i]
                val b = Shrink.read(c, uris[i], still = true) { pw, ph ->
                    val flat = s.turns % 2 == 1
                    (max(r.width() / (if (flat) ph else pw), r.height() / (if (flat) pw else ph)) * s.zoom).coerceAtMost(1f)
                } ?: error("Can't read it")
                b.also { last = it }
            }
        } catch (e: Throwable) { out.recycle(); if (e is Exception || e is OutOfMemoryError) return null else throw e } finally { last?.recycle() }
        return out
    }
}
