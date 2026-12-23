package space.vortexmc.sleeve

import kotlin.math.exp

fun luma(r: Float, g: Float, b: Float) = 0.2126f * r + 0.7152f * g + 0.0722f * b
fun smooth(from: Float, to: Float, x: Float): Float { val t = ((x - from) / (to - from)).coerceIn(0f, 1f); return t * t * (3 - 2 * t) }
fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

/** A tone curve from 0..1 to 0..1. */
class Curve(f: (Float) -> Float) {
    private val v = FloatArray(1025) { f(it / 1024f).coerceIn(0f, 1f) }
    fun at(x: Float): Float { val p = x.coerceIn(0f, 1f) * 1024; val i = minOf(1023, p.toInt()); return mix(v[i], v[i + 1], p - i) }

    companion object {
        /** A smooth curve through x, y, x, y and so on, which never turns back between two points. */
        fun through(vararg p: Float): Curve {
            val n = p.size / 2
            val slope = FloatArray(n - 1) { (p[2 * it + 3] - p[2 * it + 1]) / (p[2 * it + 2] - p[2 * it]) }
            val m = FloatArray(n) {
                if (it == 0) slope[0] else if (it == n - 1) slope[n - 2] else {
                    val a = slope[it - 1]; val b = slope[it]
                    if (a * b <= 0) 0f else 2 * a * b / (a + b)
                }
            }
            return Curve { x ->
                var i = 0
                while (i < n - 2 && x > p[2 * i + 2]) i++
                val d = p[2 * i + 2] - p[2 * i]; val t = (x - p[2 * i]) / d; val t2 = t * t; val t3 = t2 * t
                (2 * t3 - 3 * t2 + 1) * p[2 * i + 1] + (t3 - 2 * t2 + t) * d * m[i] + (3 * t2 - 2 * t3) * p[2 * i + 3] + (t3 - t2) * d * m[i + 1]
            }
        }
    }
}

/** The steps that work on one color at a time, each on red, green and blue from 0 to 1. Black and white points stay where they are, so nothing clips. */
class ColorMath private constructor(private val steps: List<(FloatArray) -> Unit>) {
    fun run(p: FloatArray) { for (s in steps) s(p) }

    companion object {
        /** Null when the look changes no color. [fix] is only asked for when it is needed. */
        fun of(l: Look, fix: () -> Fix): ColorMath? {
            val steps = ArrayList<(FloatArray) -> Unit>()
            if (l.fix > 0) steps += fix().step(l.fix)
            val filter = Filters.of(l.filter)
            if (filter != null && l.strength > 0) steps += { p ->
                val r = p[0]; val g = p[1]; val b = p[2]
                filter.run(p)
                p[0] = mix(r, p[0], l.strength); p[1] = mix(g, p[1], l.strength); p[2] = mix(b, p[2], l.strength)
            }
            if (l.brightness != 0f || l.contrast != 0f || l.highlights != 0f || l.shadows != 0f) {
                val c = Curve { x -> brighten(contrast(1 - top(1 - top(x, l.highlights), -l.shadows), l.contrast), l.brightness * 1.5f) }
                steps += { tone(it, c) }
            }
            if (l.warmth != 0f || l.tint != 0f) {
                val g = cast(l.warmth, l.tint)
                steps += { gain(it, g) }
            }
            if (l.color != 0f) steps += { color(it, l.color) }
            if (l.fade > 0) steps += { p ->
                color(p, -0.2f * l.fade)
                for (i in 0..2) p[i] = mix(p[i], 0.17f + 0.78f * p[i], l.fade)
            }
            return if (steps.isEmpty()) null else ColorMath(steps)
        }

        /** Lifts the middle for [k] above 0 and lowers it by the exact opposite below. */
        fun brighten(x: Float, k: Float) = if (k >= 0) x * (1 + k) / (1 + k * x) else x / (1 - k * (1 - x))

        fun contrast(x: Float, a: Float): Float {
            val u = 2 * x - 1; val d = if (u < 0) -u else u
            val v = if (a >= 0) u * (1 + 1.1f * a) / (1 + 1.1f * a * d) else u / (1 - 0.4f * a * (1 - d)) * (1 + 0.22f * a)
            return (v + 1) / 2
        }

        /** Moves only the bright end. The dark end is the same thing upside down. */
        private fun top(x: Float, a: Float) = if (a == 0f) x else x + smooth(0.15f, 0.85f, x) * (brighten(x, a * 1.3f) - x)

        fun cast(warmth: Float, tint: Float) =
            floatArrayOf(exp(0.14f * warmth + 0.06f * tint), exp(0.02f * warmth - 0.09f * tint), exp(-0.25f * warmth + 0.06f * tint))

        /**
         * A curve that keeps the hue. Curves on each color wash out what they lift, and scaling by brightness alone makes it garish,
         * so this is some of both.
         */
        fun tone(p: FloatArray, c: Curve) {
            val hi = maxOf(p[0], p[1], p[2]); val lo = minOf(p[0], p[1], p[2])
            val y = luma(p[0], p[1], p[2])
            val a = c.at(hi); val b = c.at(lo); val to = c.at(y)
            val k = if (hi - lo > 1e-4f) (a - b) / (hi - lo) else 0f
            val s = if (y > 1e-4f) minOf(to / y, 2.2f) else 1f
            val rest = to - y * s
            var fit = 1f
            if (hi * s + rest > 1) fit = minOf(fit, (1 - to) / (hi * s + rest - to))
            if (lo * s + rest < 0) fit = minOf(fit, to / (to - lo * s - rest))
            for (i in 0..2) p[i] = mix(b + (p[i] - lo) * k, to + (p[i] * s + rest - to) * fit, 0.4f)
        }

        /** Multiplies the three colors and keeps the brightness. */
        fun gain(p: FloatArray, g: FloatArray) {
            val y = luma(p[0], p[1], p[2])
            for (i in 0..2) p[i] *= g[i]
            val z = luma(p[0], p[1], p[2])
            if (z > 1e-5f) for (i in 0..2) p[i] *= y / z
            settle(p)
        }

        /** Brings a color back into range: half by making it paler, half by making it darker, so tinted whites still show a tint. */
        fun settle(p: FloatArray) {
            var y = luma(p[0], p[1], p[2])
            val hi = maxOf(p[0], p[1], p[2])
            if (hi > 1) {
                val t = if (y < 1) (1 - y) / (hi - y) else 0f; val top = minOf(y, 1f)
                for (i in 0..2) p[i] = (top + (p[i] - y) * t + p[i] / hi) / 2
                y = luma(p[0], p[1], p[2])
            }
            val lo = minOf(p[0], p[1], p[2])
            if (lo < 0) { val t = if (y > 0) y / (y - lo) else 0f; for (i in 0..2) p[i] = maxOf(0f, y + (p[i] - y) * t) }
        }

        /** Down to black and white at -1. Upwards it lifts pale colors most, and skin and strong colors least. */
        fun color(p: FloatArray, a: Float) {
            val y = luma(p[0], p[1], p[2])
            var k = 1 + a
            if (a > 0) {
                val hi = maxOf(p[0], p[1], p[2]); val lo = minOf(p[0], p[1], p[2])
                if (hi - lo < 1e-4f) return
                val s = (hi - lo) / hi
                k = 1 + a * (0.2f + (1 - s) * smooth(0f, 0.12f, s)) * (1 - 0.6f * skin(p, 0.25f))
            }
            var fit = 1f
            for (i in 0..2) {
                val v = (p[i] - y) * k
                if (y + v > 1) fit = minOf(fit, (1 - y) / v) else if (y + v < 0) fit = minOf(fit, -y / v)
            }
            for (i in 0..2) p[i] = y + (p[i] - y) * k * fit
        }

        /** How much a color could be skin, light or dark, from 0 to 1. Paler ones than [sure] count less. */
        fun skin(p: FloatArray, sure: Float): Float {
            val hi = maxOf(p[0], p[1], p[2]); val lo = minOf(p[0], p[1], p[2])
            if (hi - lo < 1e-4f) return 0f
            val s = (hi - lo) / hi; val h = hue(p, hi, lo)
            return smooth(0.05f, 0.35f, h) * (1 - smooth(0.8f, 1.1f, h)) * smooth(0.1f, sure, s) * (1 - smooth(0.65f, 0.9f, s))
        }

        /** 0 red, 1 yellow, 2 green, 3 cyan, 4 blue, 5 magenta. */
        fun hue(p: FloatArray, hi: Float, lo: Float): Float {
            val d = hi - lo
            val h = if (hi == p[0]) (p[1] - p[2]) / d else if (hi == p[1]) 2 + (p[2] - p[0]) / d else 4 + (p[0] - p[1]) / d
            return if (h < 0) h + 6 else h
        }
    }
}
