package space.vortexmc.sleeve

import android.graphics.Bitmap
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sqrt

/** What the one-tap fix does to one photo at full strength. Light values run from 0 to 1. */
class Fix(
    /** The darkest and brightest light in the photo, and where they go. */
    private val dark: Float, private val darkTo: Float, private val bright: Float, private val brightTo: Float,
    private val lift: Float, private val contrast: Float, private val gains: FloatArray,
) {
    fun step(strength: Float): (FloatArray) -> Unit {
        val a = mix(dark, darkTo, strength); val b = mix(bright, brightTo, strength); val slope = (b - a) / (bright - dark)
        // Straight between the two points, with soft ends beyond them so nothing clips.
        fun levels(x: Float) = when {
            x < dark -> a * (x / dark).pow(slope * dark / a)
            x > bright -> 1 - (1 - b) * ((1 - x) / (1 - bright)).pow(slope * (1 - bright) / (1 - b))
            else -> a + (x - dark) * slope
        }
        val c = Curve { x -> ColorMath.contrast(ColorMath.brighten(levels(x), lift * strength), contrast * strength) }
        val g = FloatArray(3) { gains[it].pow(strength) }
        return { ColorMath.gain(it, g); ColorMath.tone(it, c) }
    }

    companion object {
        private const val SIDE = 256
        private val known = WeakHashMap<Bitmap, Fix>()

        fun of(b: Bitmap): Fix = synchronized(known) { known[b] } ?: study(b).also { synchronized(known) { known[b] = it } }

        /** The photo averaged down to [SIDE], as red, green, blue, red and so on, without see-through parts. The same for the preview and the full photo. */
        private fun small(src: Bitmap): FloatArray {
            val from = Tones.readable(src)
            val w = from.width; val h = from.height; val long = maxOf(w, h)
            val cols = maxOf(1, minOf(w, w * SIDE / long)); val rows = maxOf(1, minOf(h, h * SIDE / long))
            // A few pixels of every square are plenty in a large photo.
            val step = maxOf(1, long / SIDE / 8)
            val out = FloatArray(cols * rows * 3)
            val solid = BooleanArray(cols * rows)
            val parts = minOf(rows, 16)
            Tones.each(parts) { part ->
                val strip = Tones.Strip(from, 1)
                for (row in rows * part / parts until rows * (part + 1) / parts) {
                    val sum = IntArray(cols * 3); val count = IntArray(cols)
                    for (y in (row.toLong() * h / rows).toInt() until ((row + 1L) * h / rows).toInt() step step) {
                        val px = strip.read(y, 1)
                        for (x in 0 until w step step) {
                            val c = px[x]
                            if (c ushr 24 < 128) continue
                            val i = (x.toLong() * cols / w).toInt()
                            sum[i * 3] += c shr 16 and 255; sum[i * 3 + 1] += c shr 8 and 255; sum[i * 3 + 2] += c and 255; count[i]++
                        }
                    }
                    for (i in 0 until cols * 3) out[row * cols * 3 + i] = sum[i] / 255f / maxOf(1, count[i / 3])
                    for (i in 0 until cols) solid[row * cols + i] = count[i] > 0
                }
                strip.close()
            }
            if (from !== src) from.recycle()
            var n = 0
            for (i in solid.indices) if (solid[i]) { out.copyInto(out, n * 3, i * 3, i * 3 + 3); n++ }
            return out.copyOf(n * 3)
        }

        private fun study(b: Bitmap): Fix {
            val p = small(b); val n = p.size / 3
            if (n == 0) return Fix(0f, 0f, 1f, 1f, 0f, 0f, floatArrayOf(1f, 1f, 1f))
            val light = FloatArray(n) { luma(p[it * 3], p[it * 3 + 1], p[it * 3 + 2]) }
            val sorted = light.sortedArray()
            // Averages over a stretch, because a single value can jump in a picture with a few plain areas.
            fun part(from: Float, to: Float): Float { var s = 0f; for (i in 0..20) s += sorted[(mix(from, to, i / 20f) * (n - 1)).toInt()] / 21; return s }
            val lo = part(0f, 0.012f); val hi = part(0.988f, 1f); val middle = part(0.35f, 0.65f)
            var mean = 0f; for (v in light) mean += v / n
            var spread = 0f; for (v in light) spread += (v - mean) * (v - mean) / n
            spread = sqrt(spread)
            // Mostly black with a few lights is a night scene, and it should stay one.
            val night = smooth(0.3f, 0.6f, sorted.count { it < 0.13f } / n.toFloat())
            val awake = 1 - 0.8f * night
            // A nearly even picture has nothing to stretch.
            val room = smooth(0.08f, 0.3f, hi - lo)
            val dark = lo.coerceIn(0f, 0.3f); val bright = hi.coerceAtLeast(0.35f)
            val darkTo = dark - minOf(0.8f * dark, 0.11f) * room * smooth(0f, 0.04f, dark)
            val brightTo = bright + minOf(0.97f - bright, bright * 0.35f).coerceAtLeast(0f) * 0.85f * room * awake
            val now = ((middle - dark) / (bright - dark)).coerceIn(0f, 1f) * (brightTo - darkTo) + darkTo
            val short = ((0.44f - now) / 0.44f).coerceIn(0f, 1f)
            val lift = 1.5f * short * smooth(0f, 0.45f, short) * awake
            val after = spread * (brightTo - darkTo) / (bright - dark)
            val contrast = 0.6f * ((0.17f - after) / 0.17f).coerceIn(0f, 1f) * awake * room
            return Fix(dark, darkTo, bright, brightTo, lift, contrast, balance(p, light, middle))
        }

        /**
         * A color cast shows in the grays, and in the dark ones as much as in the bright ones. A blue sky or a warm lamp doesn't,
         * so only what both halves agree on is taken out, and less of it the stronger it is.
         */
        private fun balance(p: FloatArray, light: FloatArray, middle: Float): FloatArray {
            val sums = Array(2) { FloatArray(3) } // for each half: red and blue against green, and how many
            var all = 0f; var allSquared = 0f; var colored = 0
            for (i in light.indices) {
                val y = light[i]
                if (y < 0.06f || y > 0.97f) continue
                val r = (p[i * 3] - p[i * 3 + 1]) / y; val b = (p[i * 3 + 2] - p[i * 3 + 1]) / y
                all += r - b; allSquared += (r - b) * (r - b); colored++
                val near = 1 - smooth(0.12f, 0.45f, maxOf(abs(r), abs(b), abs(r - b)))
                val high = smooth(middle - 0.1f, middle + 0.1f, y)
                for (half in 0..1) { val s = sums[half]; val much = near * if (half == 0) 1 - high else high; s[0] += r * much; s[1] += b * much; s[2] += much }
            }
            val enough = light.size * 0.04f
            if (sums[0][2] < enough || sums[1][2] < enough) return floatArrayOf(1f, 1f, 1f)
            // The same tint everywhere was put there on purpose, as in a sepia picture.
            val mean = all / colored
            val varied = smooth(0.03f, 0.09f, sqrt(maxOf(0f, allSquared / colored - mean * mean)))
            fun shared(i: Int): Float {
                val a = sums[0][i] / sums[0][2]; val b = sums[1][i] / sums[1][2]
                return if (a * b <= 0) 0f else sign(a) * minOf(abs(a), abs(b))
            }
            val r = shared(0); val b = shared(1)
            val mild = 1 - smooth(0.12f, 0.35f, maxOf(abs(r), abs(b), abs(r - b)))
            return floatArrayOf(1 / (1 + r * 0.8f * mild * varied), 1f, 1 / (1 + b * 0.8f * mild * varied))
        }
    }
}
