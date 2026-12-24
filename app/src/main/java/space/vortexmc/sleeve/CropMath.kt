package space.vortexmc.sleeve

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Middle and half sizes, in photo units, measured from the middle of the photo. */
data class Box(val x: Double, val y: Double, val a: Double, val b: Double) {
    fun turned() = Box(-y, x, b, a)
    fun mirrored() = Box(-x, y, a, b)
}

/**
 * The geometry of cropping one photo of [w] by [h] pixels, whose original is [longest] pixels on its longer side.
 *
 * Boxes are upright, as on the screen. A box is "level" when only its middle is turned back along with the tilt, so it says which
 * spot of the photo it looks at, whatever the tilt is.
 */
class CropMath(private val w: Int, private val h: Int, longest: Int = max(w, h)) {
    private val long = max(w, h).toDouble()
    private val short = min(w, h) / long
    /** Tilted edges are smooth, so a tilted crop stays a pixel away from them. */
    private val slack = min(1 / long, short / 10)
    /** The least half size of a crop. */
    private val least = min(LEAST / longest.toDouble(), short / 3) / 2

    private fun halfW(s: Shape) = s.turnedWidth(w, h) / long / 2
    private fun halfH(s: Shape) = s.turnedHeight(w, h) / long / 2

    fun box(s: Shape) = Box((s.left + s.right - 1.0) * halfW(s), (s.top + s.bottom - 1.0) * halfH(s), (s.right - s.left.toDouble()) * halfW(s), (s.bottom - s.top.toDouble()) * halfH(s))

    fun with(s: Shape, b: Box): Shape {
        val x = halfW(s) * 2; val y = halfH(s) * 2
        return s.copy(left = part((b.x - b.a) / x), top = part((b.y - b.b) / y), right = part((b.x + b.a) / x), bottom = part((b.y + b.b) / y))
    }
    /** Rounding must not leave a whole photo looking cropped. */
    private fun part(v: Double) = if (abs(v + 0.5) < CLOSE) 0f else if (abs(v - 0.5) < CLOSE) 1f else (v + 0.5).toFloat()

    /** Width / height that the crop must keep, 0 when it is free. */
    fun ratio(s: Shape, ratio: Float = s.ratio) = if (ratio < 0) halfW(s) / halfH(s) else ratio.toDouble()

    fun level(s: Shape, b: Box) = b.copy(x = unturnX(s.tilt, b.x, b.y), y = unturnY(s.tilt, b.x, b.y))
    private fun unlevel(s: Shape, b: Box) = b.copy(x = unturnX(-s.tilt, b.x, b.y), y = unturnY(-s.tilt, b.x, b.y))
    private fun unturnX(tilt: Float, x: Double, y: Double) = Math.toRadians(tilt.toDouble()).let { x * cos(it) + y * sin(it) }
    private fun unturnY(tilt: Float, x: Double, y: Double) = Math.toRadians(tilt.toDouble()).let { y * cos(it) - x * sin(it) }

    private fun roomX(s: Shape) = halfW(s) - if (s.tilt == 0f) 0.0 else slack
    private fun roomY(s: Shape) = halfH(s) - if (s.tilt == 0f) 0.0 else slack

    /** True when no corner of the crop is outside the tilted photo. */
    fun inside(s: Shape): Boolean {
        val b = box(s)
        return listOf(b.x - b.a to b.y - b.b, b.x + b.a to b.y - b.b, b.x + b.a to b.y + b.b, b.x - b.a to b.y + b.b).all { (x, y) ->
            abs(unturnX(s.tilt, x, y)) <= halfW(s) + CLOSE && abs(unturnY(s.tilt, x, y)) <= halfH(s) + CLOSE
        }
    }

    /** The nearest box that lies on the photo: smaller only if it has to be, then moved only as far as it must. */
    private fun fit(s: Shape, want: Box): Box {
        val t = Math.toRadians(abs(s.tilt).toDouble()); val sin = sin(t); val cos = cos(t)
        val x = roomX(s); val y = roomY(s)
        val k = minOf(1.0, x / (want.a * cos + want.b * sin), y / (want.a * sin + want.b * cos))
        var a = want.a * k; var b = want.b * k
        // Long thin crops stop getting thinner and lose length instead.
        val thin = min(least, min(want.a, want.b))
        if (b < thin && b <= a) { b = thin; a = minOf(want.a, (x - b * sin) / cos, if (sin > 0) (y - b * cos) / sin else want.a) }
        else if (a < thin) { a = thin; b = minOf(want.b, (y - a * sin) / cos, if (sin > 0) (x - a * cos) / sin else want.b) }
        val at = level(s, want)
        val farX = max(0.0, x - a * cos - b * sin); val farY = max(0.0, y - a * sin - b * cos)
        return unlevel(s, Box(at.x.coerceIn(-farX, farX), at.y.coerceIn(-farY, farY), a, b))
    }

    /** The smallest box of the shape [ratio] around [b]. */
    fun cover(b: Box, ratio: Double): Box {
        if (ratio == 0.0) return b
        val a = max(b.a, b.b * ratio)
        return b.copy(a = a, b = a / ratio)
    }

    /** The crop that comes closest to the [level] box someone chose, at the tilt and [ratio] given. */
    fun place(s: Shape, level: Box, ratio: Float = s.ratio): Shape {
        val r = ratio(s, ratio)
        val b = fit(s, unlevel(s, cover(level, r)))
        // A very long shape can't always be kept on a tilted photo. Then the crop is free.
        return with(s, b).copy(ratio = if (r > 0 && abs(b.a / b.b / r - 1) > 0.001) 0f else ratio)
    }

    fun move(s: Shape, b: Box, dx: Double, dy: Double) = fit(s, b.copy(x = b.x + dx, y = b.y + dy))

    /** Zooms the picture under the box by [k] around the point [x], [y]. */
    fun zoom(s: Shape, b: Box, k: Double, x: Double, y: Double): Box {
        val f = max(1 / k, min(1.0, least / min(b.a, b.b)))
        return fit(s, Box(x + (b.x - x) * f, y + (b.y - y) * f, b.a * f, b.b * f))
    }

    /** [b] with the sides in [grab] dragged by [dx], [dy]. The sides across from them stay where they are. */
    fun drag(s: Shape, b: Box, grab: Int, dx: Double, dy: Double): Box {
        val sx = if (grab and LEFT != 0) -1 else if (grab and RIGHT != 0) 1 else 0
        val sy = if (grab and TOP != 0) -1 else if (grab and BOTTOM != 0) 1 else 0
        val r = ratio(s)
        val slim = 2 * min(least, min(b.a, b.b))
        // The corner that stays, or the middle of the side that does.
        val px = b.x - sx * b.a; val py = b.y - sy * b.b
        var wide = b.a * 2; var high = b.b * 2
        if (r > 0) {
            wide = max(((wide + sx * dx) * r + high + sy * dy) * r / (r * r + 1), slim * max(1.0, r))
            high = wide / r
        } else if (sx == 0 || sy == 0) {
            wide = max(wide + sx * dx, if (sx == 0) 0.0 else slim); high = max(high + sy * dy, if (sy == 0) 0.0 else slim)
        } else {
            var x = px + sx * wide + dx; var y = py + sy * high + dy
            // Each corner that moves is pushed back onto the photo in turn until none is outside, so a finger can slide along a tilted edge.
            repeat(24) {
                val back = onto(s, x, y); x = back.first; y = back.second
                x = onto(s, x, py).first
                y = onto(s, px, y).second
                x = px + sx * max(sx * (x - px), slim); y = py + sy * max(sy * (y - py), slim)
            }
            wide = abs(x - px); high = abs(y - py)
        }
        fun made(w: Double, h: Double) = Box(px + sx * w / 2, py + sy * h / 2, w / 2, h / 2)
        if (sx == 0 || sy == 0) return between(b, made(wide, high), reach(s, b, made(wide, high)))
        val dot = Box(px, py, 0.0, 0.0)
        val next = between(dot, made(wide, high), reach(s, dot, made(wide, high)))
        return if (min(next.a, next.b) * 2 < slim - CLOSE) b else next
    }

    private fun onto(s: Shape, x: Double, y: Double): Pair<Double, Double> {
        val u = unturnX(s.tilt, x, y).coerceIn(-roomX(s), roomX(s)); val v = unturnY(s.tilt, x, y).coerceIn(-roomY(s), roomY(s))
        return unturnX(-s.tilt, u, v) to unturnY(-s.tilt, u, v)
    }

    /** How far (0 to 1) [from], which is on the photo, can change into [to] before a corner leaves it. */
    private fun reach(s: Shape, from: Box, to: Box): Double {
        var t = 1.0
        fun check(was: Double, now: Double, room: Double) { if (now > room + CLOSE / 10) t = min(t, ((room - was) / (now - was)).coerceIn(0.0, 1.0)) }
        for (i in -1..1 step 2) for (j in -1..1 step 2) {
            val x0 = from.x + i * from.a; val y0 = from.y + j * from.b; val x1 = to.x + i * to.a; val y1 = to.y + j * to.b
            val u0 = unturnX(s.tilt, x0, y0); val u1 = unturnX(s.tilt, x1, y1); val v0 = unturnY(s.tilt, x0, y0); val v1 = unturnY(s.tilt, x1, y1)
            check(u0, u1, roomX(s)); check(-u0, -u1, roomX(s)); check(v0, v1, roomY(s)); check(-v0, -v1, roomY(s))
        }
        return t
    }

    companion object {
        const val LEFT = 1; const val RIGHT = 2; const val TOP = 4; const val BOTTOM = 8
        /** The least width and height of a crop, in pixels of the original. */
        const val LEAST = 96
        private const val CLOSE = 1e-6

        fun between(p: Box, q: Box, t: Double) = Box(p.x + (q.x - p.x) * t, p.y + (q.y - p.y) * t, p.a + (q.a - p.a) * t, p.b + (q.b - p.b) * t)

        /** A quarter turn clockwise as seen on the screen. The same part of the picture stays selected. */
        fun turn(s: Shape) = Shape((s.turns + if (s.mirrored) 3 else 1) % 4, s.mirrored, s.tilt, 1 - s.bottom, s.left, 1 - s.top, s.right, turn(s.ratio))
        /** 3:4 becomes 4:3 and back, without piling up rounding errors. */
        fun turn(ratio: Float) = if (ratio <= 0) ratio else CropTool.PRESETS.map { it.second }.minBy { abs(it - 1 / ratio) }.takeIf { abs(it - 1 / ratio) < 0.01f } ?: (1 / ratio)
        /** Swaps left and right as seen on the screen. */
        fun mirror(s: Shape) = s.copy(mirrored = !s.mirrored, tilt = 0f - s.tilt, left = 1 - s.right, right = 1 - s.left)
    }
}
